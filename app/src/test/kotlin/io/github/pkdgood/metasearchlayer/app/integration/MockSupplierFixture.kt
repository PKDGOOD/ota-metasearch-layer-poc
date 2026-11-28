package io.github.pkdgood.metasearchlayer.app.integration

import org.testcontainers.containers.GenericContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.images.builder.ImageFromDockerfile
import org.testcontainers.utility.MountableFile
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * 실제 mock-supplier를 컨테이너로 띄운다. app 테스트는 mock-supplier 코드에 의존할 수 없으므로(00 문서) 이미지로만 만난다.
 *
 * 이미지는 환경 변수 `MOCK_SUPPLIER_IMAGE`가 있으면 그것을 쓰고, 없으면 `deploy/mock-supplier.Dockerfile`로 빌드한다
 * (CI에서는 빌드, 로컬에서 반복할 때는 미리 빌드한 이미지). 컨테이너는 테스트 JVM에서 한 번만 띄우고 Testcontainers가 정리한다.
 *
 * 시드 1은 검증 묶음의 고정 조합(2027-01-10, 2박, 성인 2)에서 p000001과 p000002가 모두 팔 수 있어 고른 값이다(시드 42는 p000001이 품절).
 * app과 mock이 같은 카탈로그를 만들도록 시드와 규모를 [SEED], [PROPERTIES], [REGIONS]로 두 쪽에 똑같이 준다.
 */
object MockSupplierFixture {
    const val SEED = 1L
    const val PROPERTIES = 2000
    const val REGIONS = 4
    const val SUPPLIER = "S1"

    private val repoRoot: Path = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
        .first { Files.isRegularFile(it.resolve("settings.gradle.kts")) }
    private val http: HttpClient = HttpClient.newHttpClient()

    private val container: GenericContainer<*> by lazy {
        val prebuilt = System.getenv("MOCK_SUPPLIER_IMAGE")?.takeIf { it.isNotBlank() }
        val created: GenericContainer<*> = if (prebuilt != null) GenericContainer<Nothing>(prebuilt) else GenericContainer<Nothing>(buildImage())
        created
            .withExposedPorts(8081)
            .withCopyFileToContainer(MountableFile.forHostPath(repoRoot.resolve("deploy/suppliers/S1.yaml")), "/etc/suppliers/S1.yaml")
            .withEnv("METASEARCHLAYER_MOCKSUPPLIER_SEED", SEED.toString())
            .withEnv("METASEARCHLAYER_MOCKSUPPLIER_PROPERTIES", PROPERTIES.toString())
            .withEnv("METASEARCHLAYER_MOCKSUPPLIER_REGIONS", REGIONS.toString())
            .waitingFor(Wait.forHttp("/actuator/health").forPort(8081).forStatusCode(200).withStartupTimeout(Duration.ofMinutes(3)))
            .apply { start() }
    }

    val baseUrl: String get() = "http://${container.host}:${container.getMappedPort(8081)}"

    /**
     * 시험용 프로필 디렉터리를 만든다. 저장소의 `deploy/suppliers/S1.yaml`에서 baseUrl만 컨테이너 주소로 바꾼다.
     * app의 `metasearchlayer.config.suppliers-dir`로 넘긴다.
     */
    fun profilesDir(): Path {
        val dir = Files.createTempDirectory("suppliers")
        val text = Files.readString(repoRoot.resolve("deploy/suppliers/S1.yaml")).lines().joinToString("\n") {
            if (it.startsWith("baseUrl:")) "baseUrl: \"$baseUrl\"" else it
        }
        Files.writeString(dir.resolve("S1.yaml"), text)
        dir.toFile().deleteOnExit()
        dir.resolve("S1.yaml").toFile().deleteOnExit()
        return dir
    }

    /** 상태, 혼란 값, 한도를 처음으로 되돌린다(`POST /admin/reset`). */
    fun reset() = send("POST", "/admin/reset", null)

    /** 보낸 필드만 바뀐다(`PUT /admin/suppliers/{sid}/chaos`). 예: `{"errorRate": 0.0}` */
    fun chaos(json: String) = send("PUT", "/admin/suppliers/$SUPPLIER/chaos", json)

    fun get(path: String): String = send("GET", path, null)

    private fun send(method: String, path: String, body: String?): String {
        val publisher = body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody()
        val request = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(10))
            .header("Content-Type", "application/json").method(method, publisher).build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "$method $path -> ${response.statusCode()} ${response.body()}" }
        return response.body()
    }

    private fun buildImage(): ImageFromDockerfile {
        // 저장소 전체를 보내면 build 디렉터리까지 실리므로, 이미지 빌드에 필요한 파일만 임시 디렉터리에 모은다.
        val context = Files.createTempDirectory("mock-supplier-context")
        listOf(
            "gradlew", "settings.gradle.kts", "build.gradle.kts", "gradle", "core", "app", "mock-supplier", "lab",
            "deploy/mock-supplier.Dockerfile", "deploy/entrypoint.sh", "deploy/healthcheck.sh",
        ).forEach { copyTree(repoRoot.resolve(it), context.resolve(it)) }
        return ImageFromDockerfile("metasearch-layer-mock-supplier-it", true)
            .withFileFromPath(".", context)
            .withDockerfilePath("deploy/mock-supplier.Dockerfile")
    }

    private fun copyTree(from: Path, to: Path) {
        Files.walk(from).use { paths ->
            paths.forEach { path ->
                val relative = from.relativize(path)
                if (relative.any { it.toString() == "build" || it.toString() == ".gradle" }) return@forEach
                val target = to.resolve(relative.toString())
                if (Files.isDirectory(path)) {
                    Files.createDirectories(target)
                } else {
                    Files.createDirectories(target.parent)
                    Files.copy(path, target)
                }
            }
        }
    }
}
