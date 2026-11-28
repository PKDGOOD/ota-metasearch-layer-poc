package io.github.pkdgood.metasearchlayer.lab.run

import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

data class Sample(val labels: Map<String, String>, val value: Double)

/** Prometheus 조회 API(`/api/v1/query`)의 즉시 조회. `atMs` 시점의 값을 돌려준다. */
interface PrometheusApi {
    fun query(promql: String, atMs: Long): List<Sample>
}

class HttpPrometheus(
    private val baseUrl: String,
    private val client: HttpClient = HttpClient.newHttpClient(),
) : PrometheusApi {
    private val mapper = JsonMapper.builder().build()

    override fun query(promql: String, atMs: Long): List<Sample> {
        val q = URLEncoder.encode(promql, Charsets.UTF_8)
        val uri = URI.create("${baseUrl.trimEnd('/')}/api/v1/query?query=$q&time=${atMs / 1000.0}")
        val response = client.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString())
        check(response.statusCode() == 200) { "Prometheus 조회 실패: ${response.statusCode()} ${response.body()}" }
        val root = mapper.readTree(response.body())
        check(root.get("status").asString() == "success") { "Prometheus 조회 실패: ${response.body()}" }
        return root.get("data").get("result").values().map { r ->
            val labels = r.get("metric").properties().associate { it.key to it.value.asString() }
            val raw = r.get("value").get(1).asString()
            Sample(labels, if (raw == "NaN") Double.NaN else raw.toDouble())
        }
    }
}

/** `metrics.json`에 쓰는, 실행에서 수집한 지표 원본(08 문서 5절 7단계). */
data class CollectedMetrics(
    /** `metasearchlayer_gateway_calls_on_browse_total`의 합 */
    val gatewayCallsOnBrowse: Double,
    /** 공급사 -> `mocksupplier_requests_total{outcome="rate_limited"}` */
    val rateLimited: Map<String, Double>,
    /** 공급사 -> `mocksupplier_window_requests_max` */
    val windowRequestsMax: Map<String, Double>,
    /** 공급사 -> `mocksupplier_requests_total`의 합(모든 endpoint, outcome) */
    val supplierRequests: Map<String, Double>,
    val projectorApplied: Double,
    val listRequests: Double,
    val quoteRequests: Double,
    /** 구간 이름("all", "beforeOutage", "duringOutage") -> 리스트 응답 시간 p95(ms). 데이터가 없으면 null */
    val listP95Ms: Map<String, Double?>,
    val quoteP95Ms: Double?,
    val storeMemoryMaxBytes: Double?,
)

/** 지표 수집(5절 7단계). 질의는 [PrometheusApi]에 위임한다. */
class MetricsCollector(private val api: PrometheusApi) {
    /**
     * @param startMs 부하 시작 시각, @param endMs 수집 시각
     * @param outage 중단 구간. 있으면 그 전과 그 구간의 리스트 p95를 따로 구한다.
     */
    fun collect(startMs: Long, endMs: Long, outage: LongRange?): CollectedMetrics {
        fun scalar(promql: String) = api.query(promql, endMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
        fun bySid(promql: String) = api.query(promql, endMs).associate { (it.labels["sid"] ?: "") to it.value }
        val runSec = ((endMs - startMs) / 1000).coerceAtLeast(1)

        val listP95 = mutableMapOf<String, Double?>("all" to histogramP95Ms("metasearchlayer_list_seconds", startMs, endMs))
        if (outage != null) {
            listP95["beforeOutage"] = histogramP95Ms("metasearchlayer_list_seconds", startMs, outage.first)
            listP95["duringOutage"] = histogramP95Ms("metasearchlayer_list_seconds", outage.first, outage.last)
        }
        return CollectedMetrics(
            gatewayCallsOnBrowse = scalar("sum(metasearchlayer_gateway_calls_on_browse_total)") ?: 0.0,
            rateLimited = bySid("sum by (sid) (mocksupplier_requests_total{outcome=\"rate_limited\"})"),
            windowRequestsMax = bySid("max by (sid) (mocksupplier_window_requests_max)"),
            supplierRequests = bySid("sum by (sid) (mocksupplier_requests_total)"),
            projectorApplied = scalar("sum(metasearchlayer_projector_applied_total{result=\"applied\"})") ?: 0.0,
            listRequests = scalar("sum(metasearchlayer_list_seconds_count)") ?: 0.0,
            quoteRequests = scalar("sum(metasearchlayer_quote_total)") ?: 0.0,
            listP95Ms = listP95,
            quoteP95Ms = histogramP95Ms("metasearchlayer_quote_seconds", startMs, endMs),
            storeMemoryMaxBytes = scalar("max_over_time(metasearchlayer_store_memory_bytes[${runSec}s])"),
        )
    }

    /** `[fromMs, toMs]` 구간의 히스토그램 95번째 백분위(ms). */
    fun histogramP95Ms(metric: String, fromMs: Long, toMs: Long): Double? {
        val sec = ((toMs - fromMs) / 1000).coerceAtLeast(1)
        val promql = "histogram_quantile(0.95, sum by (le) (increase(${metric}_bucket[${sec}s])))"
        val v = api.query(promql, toMs).firstOrNull()?.value ?: return null
        return if (v.isNaN()) null else v * 1000
    }
}
