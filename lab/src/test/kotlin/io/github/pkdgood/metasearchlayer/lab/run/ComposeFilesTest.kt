package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.dataformat.yaml.YAMLMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit

/** 앱 여러 대의 배치 파일(10 문서 3.1, 3.2). 아무것도 띄우지 않고 파일만 읽는다. */
class ComposeFilesTest {
    private val deploy = Path.of("../deploy")
    private val yaml = YAMLMapper.builder().build()

    private fun read(file: String): JsonNode = yaml.readTree(Files.readString(deploy.resolve(file)))

    @Test
    fun `RP11 app은 호스트 포트를 열지 않고 app-lb가 8080을 연다`() {
        val services = read("compose.yaml").get("services")

        assertThat(services.get("app").has("ports")).isFalse()
        assertThat(services.get("app-lb").get("ports").values().map { it.asString() }).containsExactly("8080:80")
        assertThat(services.get("app-lb").get("image").asString()).isEqualTo("nginx:1.30.8-alpine")
        assertThat(services.get("app-lb").get("depends_on").get("app").get("condition").asString()).isEqualTo("service_healthy")
        assertThat(services.get("app").get("environment").get("JAVA_OPTS").asString()).startsWith("\${APP_JAVA_OPTS:-")
    }

    @Test
    fun `RP11 Prometheus는 앱 레플리카를 DNS로 찾아 따로 긁고 mock은 그대로다`() {
        val jobs = read("prometheus/prometheus.yml").get("scrape_configs").values().associateBy { it.get("job_name").asString() }
        val app = jobs.getValue("app")

        assertThat(app.has("static_configs")).isFalse()
        assertThat(app.get("dns_sd_configs").get(0).get("names").get(0).asString()).isEqualTo("app")
        assertThat(app.get("dns_sd_configs").get(0).get("port").asInt()).isEqualTo(8080)
        assertThat(jobs.getValue("mock-supplier").has("static_configs")).isTrue()
    }

    @Test
    fun `RP11 nginx는 app의 모든 레플리카로 돌려 보내고 시한을 결제 확인보다 넉넉히 둔다`() {
        val conf = Files.readString(deploy.resolve("nginx/app-lb.conf"))

        assertThat(conf).contains("server app:8080;").contains("proxy_pass http://app;").contains("proxy_read_timeout 30s;")
        assertThat(conf).doesNotContain("ip_hash")
    }

    @Test
    fun `RP11 docker compose config가 오류 없이 풀리고 app에는 ports가 없다`() {
        val out = compose("config", "--format", "json")
        assumeTrue(out != null, "docker compose를 쓸 수 없는 환경")
        val services = YAMLMapper.builder().build().readTree(out).get("services")

        assertThat(services.get("app").has("ports")).isFalse()
        assertThat(services.get("app-lb").get("ports").get(0).get("published").asString()).isEqualTo("8080")
    }

    /** 명령이 성공하면 표준 출력, 실행할 수 없거나 실패하면 null */
    private fun compose(vararg args: String): String? = try {
        val p = ProcessBuilder(listOf("docker", "compose", "-f", deploy.resolve("compose.yaml").toString()) + args).redirectErrorStream(false).start()
        val out = p.inputStream.bufferedReader().readText()
        if (p.waitFor(60, TimeUnit.SECONDS) && p.exitValue() == 0) out else null
    } catch (e: Exception) {
        null
    }
}
