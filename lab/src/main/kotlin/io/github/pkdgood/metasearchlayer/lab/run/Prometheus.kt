package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.BucketCount
import io.github.pkdgood.metasearchlayer.lab.audit.BurstCalls
import io.github.pkdgood.metasearchlayer.lab.audit.CollectedMetrics
import io.github.pkdgood.metasearchlayer.lab.audit.DetailRefetchCount
import io.github.pkdgood.metasearchlayer.lab.audit.I3Metrics
import io.github.pkdgood.metasearchlayer.lab.audit.I3Plan
import io.github.pkdgood.metasearchlayer.lab.audit.I3Window
import io.github.pkdgood.metasearchlayer.lab.audit.SecRange
import io.github.pkdgood.metasearchlayer.lab.audit.ScorerHolders
import io.github.pkdgood.metasearchlayer.lab.audit.Stage3Metrics
import io.github.pkdgood.metasearchlayer.lab.audit.Stage2Metrics
import io.github.pkdgood.metasearchlayer.lab.audit.WindowMetrics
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

/** 버킷 경계가 설정에서 오는 지표의 값(08 문서 2.2). 앱 기본값은 상세 `wait-cap-ms` 1000, 서버 간 조회 `deadline-ms` 500. */
data class BucketBounds(val detailWaitCapMs: Long = 1_000, val partnerDeadlineMs: Long = 500) {
    /** 상세의 상한: `(wait-cap-ms + 100) ÷ 1000`초 */
    val detailCapSec: Double get() = (detailWaitCapMs + 100) / 1000.0
    val partnerDeadlineSec: Double get() = partnerDeadlineMs / 1000.0
}

/** 지표 수집(5절 7단계). 질의는 [PrometheusApi]에 위임한다. */
class MetricsCollector(private val api: PrometheusApi) {
    /**
     * 모든 증가량과 백분위는 부하 구간 `[startMs, endMs]`로 센다. 스크레이프가 늦게 닿는 것을 기다린
     * 시간(`evalAtMs - endMs`)은 `offset`으로 흡수해, 구간이 부하 구간과 어긋나지 않게 한다.
     * 앱 카운터도 누적값이 아니라 이 구간의 증가량이라 `--keep`으로 스택을 재사용해도 이전 실행이 섞이지 않는다.
     * @param outages 중단 구간들(절대 시각). 구간마다 직전 같은 길이 구간과 비교할 리스트 p95를 따로 구한다.
     * @param burst 버스트의 평상시 구간과 유지 구간(절대 시각). 있으면 두 구간의 공급사 호출 수를 따로 구한다.
     */
    fun collect(
        startMs: Long, endMs: Long, outages: List<LongRange>, evalAtMs: Long = endMs, burst: BurstWindows? = null,
        bounds: BucketBounds = BucketBounds(), i3: I3Plan? = null,
    ): CollectedMetrics {
        val lag = lagSec(endMs, evalAtMs)
        fun scalar(promql: String) = api.query(promql, evalAtMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
        fun bySid(promql: String) = api.query(promql, evalAtMs).associate { (it.labels["sid"] ?: "") to it.value }
        val runSec = ((endMs - startMs) / 1000).coerceAtLeast(1)
        val range = "[${runSec}s]${offset(lag)}"

        val listP95 = linkedMapOf<String, Double?>("all" to p95("metasearchlayer_list_seconds", startMs, endMs, evalAtMs))
        val incomplete = mutableSetOf<Int>()
        outages.forEachIndexed { i, o ->
            val len = o.last - o.first
            if (o.first - len < startMs) incomplete += i
            else listP95["beforeOutage$i"] = p95("metasearchlayer_list_seconds", o.first - len, o.first, evalAtMs)
            listP95["duringOutage$i"] = p95("metasearchlayer_list_seconds", o.first, o.last, evalAtMs)
        }
        return CollectedMetrics(
            gatewayCallsOnBrowse = scalar("sum(increase(metasearchlayer_gateway_calls_on_browse_total$range))") ?: 0.0,
            rateLimited = bySid("sum by (sid) (increase(mocksupplier_requests_total{outcome=\"rate_limited\"}$range))"),
            windowRequestsMax = bySid("max by (sid) (max_over_time(mocksupplier_window_requests_max$range))"),
            supplierRequestsInRun = bySid("sum by (sid) (increase(mocksupplier_requests_total$range))"),
            projectorAppliedInRun = scalar("sum(increase(metasearchlayer_projector_applied_total{result=\"applied\"}$range))") ?: 0.0,
            listRequests = scalar("sum(increase(metasearchlayer_list_seconds_count$range))") ?: 0.0,
            quoteRequests = scalar("sum(increase(metasearchlayer_quote_total$range))") ?: 0.0,
            listP95Ms = listP95,
            quoteP95Ms = p95("metasearchlayer_quote_seconds", startMs, endMs, evalAtMs),
            // 앱이 여러 대면 인스턴스마다 시리즈가 나온다. 같은 Redis를 읽으므로 가장 큰 값을 쓴다(10 문서 3.2).
            storeMemoryMaxBytes = api.query("max(max_over_time(metasearchlayer_store_memory_bytes$range))", evalAtMs)
                .map { it.value }.filter { !it.isNaN() }.maxOrNull(),
            // 발행 실패는 Kafka 콜백이 완료 시점에 세므로, 부하 시작부터 수집 시점까지로 읽는다(부하 구간이 끝난 뒤 확인된 실패 포함)
            auditPublishFailed = api.query(
                "sum by (type) (increase(metasearchlayer_audit_publish_failed_total[${((evalAtMs - startMs) / 1000).coerceAtLeast(1)}s]))",
                evalAtMs,
            ).associate { (it.labels["type"] ?: "") to it.value },
            outageBaselineIncomplete = incomplete,
            burstCalls = burst?.let { burstCalls(it, evalAtMs) },
            stage2 = stage2(startMs, endMs, evalAtMs, burst, bounds),
            stage3 = stage3(startMs, endMs, evalAtMs, i3),
        )
    }

    /** 앱 여러 대의 지표(08 문서 6.6). 시리즈가 없으면 비어 있거나 null이다. */
    private fun stage3(startMs: Long, endMs: Long, evalAtMs: Long, i3: I3Plan?): Stage3Metrics {
        val off = offset(lagSec(endMs, evalAtMs))
        val runSec = ((endMs - startMs) / 1000).coerceAtLeast(1)
        fun rows(promql: String) = api.query(promql, evalAtMs).filter { !it.value.isNaN() }
        val heldMax = rows("max_over_time((sum by (sid) (metasearchlayer_sync_scorer_held))[${runSec}s:5s]$off)")
        val heldEnd = rows("sum by (sid) (metasearchlayer_sync_scorer_held)").associate { (it.labels["sid"] ?: "") to it.value }
        return Stage3Metrics(
            replicasObserved = rows("count(up{job=\"app\"} == 1)").firstOrNull()?.value,
            grantedByInstance = rows("sum by (sid, instance) (increase(metasearchlayer_budget_granted_total[${runSec}s]$off))")
                .groupBy({ it.labels["sid"] ?: "" }, { (it.labels["instance"] ?: "") to it.value }).mapValues { it.value.toMap() },
            scorerHolders = heldMax.associate { r ->
                val sid = r.labels["sid"] ?: ""
                sid to ScorerHolders(r.value, heldEnd[sid])
            },
            i3 = i3?.let { i3Metrics(it, startMs, evalAtMs) },
        )
    }

    /** I3의 두 구간에서 공급사마다 잰 값(08 문서 6.6). 앱 지표는 모두 `sum`으로 집계한다. 못 구하면 null */
    private fun i3Metrics(plan: I3Plan, startMs: Long, evalAtMs: Long): I3Metrics {
        fun window(range: SecRange): Map<String, I3Window> {
            val sec = range.lengthSec().coerceAtLeast(1)
            val off = offset(lagSec(startMs + range.toSec * 1000, evalAtMs))
            fun value(promql: String) = api.query(promql, evalAtMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
            fun quantileMs(q: String, metric: String, sid: String) =
                value("histogram_quantile($q, sum by (le) (increase(${metric}_bucket{sid=\"$sid\"}[${sec}s]$off)))")?.let { it * 1000 }
            fun okCalls(sid: String) = value("sum(increase(metasearchlayer_sync_calls_total{sid=\"$sid\",outcome=\"ok\"}[${sec}s]$off))")
            // 결제 확인이 한 번도 없던 공급사는 시리즈가 없다. 전체 결제 확인 수가 있으면 그 공급사는 재어 본 0건이다(10 문서 6절).
            val anyQuotes = value("sum(increase(metasearchlayer_quote_seconds_count[${sec}s]$off))")
            return plan.others.associateWith { sid ->
                I3Window(
                    syncOkCalls = okCalls(sid),
                    quoteP95Ms = quantileMs("0.95", "metasearchlayer_quote_seconds", sid),
                    quotes = value("sum(increase(metasearchlayer_quote_seconds_count{sid=\"$sid\"}[${sec}s]$off))") ?: anyQuotes?.let { 0.0 },
                )
            } + plan.faulted.associateWith { sid ->
                I3Window(syncOkCalls = okCalls(sid), mockP99Ms = quantileMs("0.99", "mocksupplier_response_seconds", sid))
            }
        }
        return I3Metrics(window(plan.baseline), window(plan.fault))
    }

    /** 2단계 지표(08 문서 2.2, 6.4, 6.5). 모두 부하 구간의 증가량이고, 지표가 없으면 기본값이다. */
    private fun stage2(startMs: Long, endMs: Long, evalAtMs: Long, burst: BurstWindows?, bounds: BucketBounds): Stage2Metrics {
        val lag = lagSec(endMs, evalAtMs)
        val runSec = ((endMs - startMs) / 1000).coerceAtLeast(1)
        val range = "[${runSec}s]${offset(lag)}"
        fun scalar(promql: String) = api.query(promql, evalAtMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
        fun rows(promql: String) = api.query(promql, evalAtMs).filter { !it.value.isNaN() }
        fun bucket(metric: String, le: Double, filter: String = ""): BucketCount? {
            val within = scalar("sum(increase(${metric}_bucket{le=\"$le\"$filter}$range))") ?: return null
            val total = scalar("sum(increase(${metric}_count{${filter.removePrefix(",")}}$range))") ?: return null
            return BucketCount(within, total)
        }
        // 라벨 값 하나의 시리즈가 없는 것(예: 재조회가 한 번도 없어 refetched="true"가 없음)은 측정된 0이다.
        // 전체 지표에 값이 있을 때만 그렇게 보고, 전체가 없으면 측정 없음(null)이다.
        fun labeled(metric: String, le: Double, filter: String): BucketCount? =
            bucket(metric, le, filter) ?: if (bucket(metric, le) != null) BucketCount(0.0, 0.0) else null
        val cap = bounds.detailCapSec
        val refetched = labeled("metasearchlayer_detail_seconds", cap, ",refetched=\"true\"")
        val notRefetched = labeled("metasearchlayer_detail_seconds", cap, ",refetched=\"false\"")
        return Stage2Metrics(
            blocked = rows("sum by (sid) (increase(mocksupplier_requests_total{outcome=\"blocked\"}$range))").associate { (it.labels["sid"] ?: "") to it.value },
            detailRequests = scalar("sum(increase(metasearchlayer_detail_requests_total$range))") ?: 0.0,
            detailRequestsCalled = scalar("sum(increase(metasearchlayer_detail_requests_total{called=\"true\"}$range))") ?: 0.0,
            partnerRequests = scalar("sum(increase(metasearchlayer_partner_seconds_count$range))") ?: 0.0,
            partnerItemsPriced = scalar("sum(increase(metasearchlayer_partner_items_total{priced=\"true\"}$range))") ?: 0.0,
            partnerItemsTotal = scalar("sum(increase(metasearchlayer_partner_items_total$range))") ?: 0.0,
            detailRefetch = rows("sum by (sid, class, outcome, joined) (increase(metasearchlayer_detail_refetch_total$range))").map {
                DetailRefetchCount(it.labels["sid"] ?: "", it.labels["class"] ?: "", it.labels["outcome"] ?: "", it.labels["joined"] == "true", it.value)
            },
            listWait = rows("sum by (outcome) (increase(metasearchlayer_list_wait_total$range))").associate { (it.labels["outcome"] ?: "") to it.value },
            budgetGranted = rows("sum by (sid, class) (increase(metasearchlayer_budget_granted_total$range))")
                .groupBy({ it.labels["sid"] ?: "" }, { (it.labels["class"] ?: "") to it.value }).mapValues { it.value.toMap() },
            limitSignals = rows("sum by (sid, signal) (increase(metasearchlayer_budget_limit_signals_total$range))")
                .groupBy({ it.labels["sid"] ?: "" }, { (it.labels["signal"] ?: "") to it.value }).mapValues { it.value.toMap() },
            detailP95Ms = p95("metasearchlayer_detail_seconds", startMs, endMs, evalAtMs),
            listNowaitP95Ms = p95("metasearchlayer_list_nowait_seconds", startMs, endMs, evalAtMs),
            partnerP95Ms = p95("metasearchlayer_partner_seconds", startMs, endMs, evalAtMs),
            list300ms = bucket("metasearchlayer_list_seconds", 0.3),
            listNowait300ms = bucket("metasearchlayer_list_nowait_seconds", 0.3),
            detailNotRefetched300ms = labeled("metasearchlayer_detail_seconds", 0.3, ",refetched=\"false\""),
            detailRefetchedWithinCap = refetched,
            detailAllWithinCap = bucket("metasearchlayer_detail_seconds", cap),
            partnerWithinDeadline = bucket("metasearchlayer_partner_seconds", bounds.partnerDeadlineSec),
            syncObservationRate = rows("avg by (sid) (avg_over_time(metasearchlayer_sync_observation_rate$range))").associate { (it.labels["sid"] ?: "") to it.value },
            syncTargets = rows("max by (sid) (metasearchlayer_sync_targets)").associate { (it.labels["sid"] ?: "") to it.value },
            baselineWindow = burst?.let { windowMetrics(it.baseline, evalAtMs) },
            holdWindow = burst?.let { windowMetrics(it.hold, evalAtMs) },
        )
    }

    /** 버스트의 한 구간에서 잰 값(08 문서 6.5 `windows`). 구간이 너무 짧아도 값은 구해 본다. 못 구하면 null. */
    private fun windowMetrics(w: LongRange, evalAtMs: Long): WindowMetrics {
        val sec = ((w.last - w.first) / 1000).coerceAtLeast(1)
        val off = offset(lagSec(w.last, evalAtMs))
        fun scalar(promql: String) = api.query(promql, evalAtMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
        return WindowMetrics(
            seconds = (w.last - w.first) / 1000.0,
            supplierCallsPerSec = supplierCalls(w.first, w.last, evalAtMs)?.let { it / sec },
            quoteP95Ms = p95("metasearchlayer_quote_seconds", w.first, w.last, evalAtMs),
            listP95Ms = p95("metasearchlayer_list_seconds", w.first, w.last, evalAtMs),
            detailP95Ms = p95("metasearchlayer_detail_seconds", w.first, w.last, evalAtMs),
            detailRefetchNoBudget = scalar("sum(increase(metasearchlayer_detail_refetch_total{class=\"DETAIL\",outcome=\"NO_BUDGET\"}[${sec}s]$off))"),
            grantedPerSec = api.query("sum by (class) (increase(metasearchlayer_budget_granted_total[${sec}s]$off))", evalAtMs)
                .filter { !it.value.isNaN() }.associate { (it.labels["class"] ?: "") to it.value / sec },
        )
    }

    private fun burstCalls(w: BurstWindows, evalAtMs: Long): BurstCalls {
        val baselineSec = (w.baseline.last - w.baseline.first) / 1000.0
        val holdSec = (w.hold.last - w.hold.first) / 1000.0
        val baseline = if (baselineSec < BurstShape.MIN_BASELINE_SEC) null else supplierCalls(w.baseline.first, w.baseline.last, evalAtMs)
        val hold = if (holdSec < BurstShape.MIN_HOLD_SEC) null else supplierCalls(w.hold.first, w.hold.last, evalAtMs)
        return BurstCalls(baselineSec, baseline, holdSec, hold)
    }

    /** `[fromMs, toMs]` 구간의 `mocksupplier_requests_total` 증가량(공급사 합). 값이 없거나 NaN이면 null(측정 없음) */
    private fun supplierCalls(fromMs: Long, toMs: Long, evalAtMs: Long): Double? {
        val sec = ((toMs - fromMs) / 1000).coerceAtLeast(1)
        val promql = "sum(increase(mocksupplier_requests_total[${sec}s]${offset(lagSec(toMs, evalAtMs))}))"
        return api.query(promql, evalAtMs).firstOrNull()?.value?.takeUnless { it.isNaN() }
    }

    private fun lagSec(endMs: Long, evalAtMs: Long) = ((evalAtMs - endMs) / 1000).coerceAtLeast(0)

    private fun offset(lagSec: Long) = if (lagSec > 0) " offset ${lagSec}s" else ""

    /** `[fromMs, toMs]` 구간의 히스토그램 95번째 백분위(ms). `evalAtMs`는 질의 시각이고, 구간은 그만큼 `offset`으로 당긴다. */
    fun p95(metric: String, fromMs: Long, toMs: Long, evalAtMs: Long = toMs): Double? {
        val sec = ((toMs - fromMs) / 1000).coerceAtLeast(1)
        val promql = "histogram_quantile(0.95, sum by (le) (increase(${metric}_bucket[${sec}s]${offset(lagSec(toMs, evalAtMs))})))"
        val v = api.query(promql, evalAtMs).firstOrNull()?.value ?: return null
        return if (v.isNaN()) null else v * 1000
    }
}
