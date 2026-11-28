package io.github.pkdgood.metasearchlayer.mocksupplier.profile

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import tools.jackson.dataformat.yaml.YAMLMapper
import tools.jackson.module.kotlin.KotlinModule
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory

/** 공급사 프로필 파일 하나(deploy/suppliers 디렉터리). 형식은 03 문서의 3절. app과 mock-supplier가 같은 파일을 읽는다. */
@JsonIgnoreProperties(ignoreUnknown = true)
data class SupplierProfile(
    val id: String,
    val dialect: String,
    val share: Double,
    val batchSize: Int,
    val rateTypes: List<String>,
    val limit: LimitProfile,
    val priceCheckValidity: String,
    val latency: LatencyProfile,
    val errorRate: Double,
    val changeRatePerHour: Double,
    val auth: AuthProfile,
    val baseUrl: String? = null,
) {
    val priceCheckValidityMs: Long get() = parseDurationMs(priceCheckValidity)

    init {
        require(batchSize >= 1) { "batchSize는 1 이상: $batchSize" }
        require(rateTypes.isNotEmpty()) { "rateTypes가 비어 있음" }
        require(errorRate in 0.0..1.0) { "errorRate 범위를 벗어남: $errorRate" }
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class LimitProfile(val kind: String, val permits: Int, val per: String, val windowAligned: Boolean = false) {
    val perMs: Long get() = parseDurationMs(per)
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class LatencyProfile(val p50: String, val p99: String) {
    val p50Ms: Long get() = parseDurationMs(p50)
    val p99Ms: Long get() = parseDurationMs(p99)
}

@JsonIgnoreProperties(ignoreUnknown = true)
data class AuthProfile(val key: String, val secret: String)

private val DURATION = Regex("""(\d+)(ms|s|m|h)""")

/** "400ms", "3s", "60s", "5m", "1h" */
fun parseDurationMs(text: String): Long {
    val m = requireNotNull(DURATION.matchEntire(text.trim())) { "시간 표기가 아님: $text" }
    val n = m.groupValues[1].toLong()
    return when (m.groupValues[2]) {
        "ms" -> n
        "s" -> n * 1_000
        "m" -> n * 60_000
        else -> n * 3_600_000
    }
}

object ProfileLoader {
    private val mapper: YAMLMapper = YAMLMapper.builder().addModule(KotlinModule.Builder().build()).build()

    fun parse(yaml: String): SupplierProfile = mapper.readValue(yaml, SupplierProfile::class.java)

    /**
     * 디렉터리의 yaml 파일을 모두 읽는다. 기본 위치 `deploy/suppliers`가 없으면 한 단계 위(모듈 디렉터리에서
     * 실행한 경우)를 찾는다. 어디에도 없으면 실패한다.
     */
    fun loadDirectory(dir: String): List<SupplierProfile> {
        val path = listOf(Path.of(dir), Path.of("..").resolve(dir)).firstOrNull { it.isDirectory() }
            ?: error("공급사 프로필 디렉터리를 찾지 못함: $dir")
        Files.list(path).use { files ->
            return files.filter { it.extension == "yaml" }.sorted().map { parse(Files.readString(it)) }.toList()
        }
    }
}
