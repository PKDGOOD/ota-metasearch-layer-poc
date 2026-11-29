package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.AuditLog
import io.github.pkdgood.metasearchlayer.lab.audit.CollectedMetrics
import io.github.pkdgood.metasearchlayer.lab.audit.I3Plan
import io.github.pkdgood.metasearchlayer.lab.audit.LegacyModel
import io.github.pkdgood.metasearchlayer.lab.audit.RedisSnapshot
import io.github.pkdgood.metasearchlayer.lab.audit.SupplierLimit
import io.github.pkdgood.metasearchlayer.lab.audit.Theory
import java.nio.file.Path
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneOffset

data class Endpoints(
    val app: String = "http://localhost:8080",
    val mock: String = "http://localhost:8081",
    val prometheus: String = "http://localhost:9090",
    val kafka: String = "localhost:9092",
)

/** 부하를 건 시간 구간 */
data class LoadWindow(val startMs: Long, val endMs: Long)

/**
 * @property redisSnapshot 부하가 끝난 직후 읽은 `seen:stays`와 `demand:` 키(08 문서 5절 7단계). 읽지 못하면 null이고 이유는 [redisSnapshotNote]
 */
data class Collected(
    val metrics: CollectedMetrics,
    val auditLines: List<String>,
    val redisSnapshot: RedisSnapshot? = null,
    val redisSnapshotNote: String? = null,
)

/**
 * `lab run`의 2 ~ 9단계(08 문서 5절). 단계마다 따로 부를 수 있는 함수다.
 * 바깥 세계는 생성자로 받는 인터페이스로만 만난다. `mock-supplier`와 `app`의 코드는 쓰지 않는다.
 */
class LabSteps(
    private val repoRoot: Path,
    private val commands: CommandRunner,
    private val pause: Pause,
    private val admin: AdminApi,
    private val prometheus: PrometheusApi,
    private val auditSource: AuditSource,
    /** 이름 -> 건강한지. 3단계가 모두 건강해질 때까지 기다린다 */
    private val healthChecks: Map<String, () -> Boolean>,
    private val endpoints: Endpoints = Endpoints(),
    private val composeFile: String = "deploy/compose.yaml",
    private val log: (String) -> Unit = { System.err.println(it) },
) {
    private fun compose(vararg args: String) = listOf("docker", "compose", "-f", composeFile) + args

    /**
     * 2단계: Redis, Kafka, Prometheus, mock-supplier, app(`replicas`대), app-lb를 띄운다. 시드와 규모는 환경 변수로 넘긴다.
     * 레플리카가 2 이상이면 `APP_JAVA_OPTS`로 앱 힙을 줄인다(08 문서 5절).
     */
    fun startStack(s: Scenario) {
        val env = mapOf(
            "SEED" to s.seed.toString(),
            "DATA_PROPERTIES" to s.data.properties.toString(),
            "DATA_REGIONS" to s.data.regions.toString(),
            "DATA_DAYS" to s.data.days.toString(),
            "DATA_LOS_RULE_RATIO" to s.data.losRuleRatio.toString(),
            "SUPPLIERS" to s.suppliers.joinToString(","),
            "SYNC_POLICY" to s.sync.policy,
            "SYNC_PACKING" to s.sync.packing.toString(),
            "PRICES_SKEW" to s.prices.skew.toString(),
        ) + listOfNotNull(
            appJavaOpts(s)?.let { "APP_JAVA_OPTS" to it },
            s.detail?.recheckThreshold?.let { "DETAIL_RECHECK_THRESHOLD" to it.toString() },
            s.detail?.waitCapMs?.let { "DETAIL_WAIT_CAP_MS" to it.toString() },
            s.budget?.detailShare?.let { "BUDGET_SHARE_DETAIL" to it.toString() },
            s.budget?.listWaitShare?.let { "BUDGET_SHARE_LIST_WAIT" to it.toString() },
            s.audit?.listSampleRate?.let { "AUDIT_LIST_SAMPLE_RATE" to it.toString() },
            s.audit?.coverageSampleRate?.let { "AUDIT_COVERAGE_SAMPLE_RATE" to it.toString() },
        )
        // 이미지를 늘 지금 코드로 다시 빌드한다. 빌드하지 않으면 예전 이미지로 실험이 돈다(docs/results/stage-1-runlog.md 실행 3).
        val up = compose("up", "-d", "--build", "--scale", "app=${s.replicaCount}", "redis", "kafka", "prometheus", "mock-supplier", "app", "app-lb")
        val r = commands.run(up, env)
        if (r.exitCode != 0) throw LabRunException("compose up 실패(${r.exitCode}): ${r.output.takeLast(2000)}")
    }

    /**
     * 3단계: 모두 건강해질 때까지 기다린다(최대 2분). `replicas`가 2 이상이면 Prometheus가 앱 레플리카를 모두
     * 건강하게 보는지(`count(up{job="app"} == 1)`)도 본다. 1이면 앱 주소가 건강한 것으로 충분하다(2단계와 같다).
     */
    fun awaitHealthy(timeoutMs: Long = 120_000, pollMs: Long = 2_000, replicas: Int = 1) {
        val deadline = pause.nowMs() + timeoutMs
        val checks = if (replicas < 2) healthChecks else healthChecks + ("app-replicas($replicas)" to { appReplicasUp() == replicas })
        while (true) {
            val down = checks.filterValues { !it() }.keys
            if (down.isEmpty()) return
            if (pause.nowMs() >= deadline) throw LabRunException("건강해지지 않음: $down")
            pause.sleep(pollMs)
        }
    }

    private fun appReplicasUp(): Int? = try {
        prometheus.query("count(up{job=\"app\"} == 1)", pause.nowMs()).firstOrNull()?.value?.takeUnless { it.isNaN() }?.toInt()
    } catch (e: Exception) {
        null
    }

    /** 4단계: mock을 초기 상태로 되돌리고 `supplierOverrides`를 건다. */
    fun resetAndOverride(s: Scenario) {
        admin.reset()
        s.supplierOverrides.forEach { (sid, set) -> admin.chaos(sid, set) }
    }

    /** `warmStays`만큼 `seen:stays`에 넣을 (지역 ID, 조합) 목록 */
    fun warmTargets(s: Scenario, today: LocalDate): List<Pair<String, StayCandidate>> {
        val universe = StayUniverse.build(s.seed, s.traffic.stayUniverse, today)
        return StayUniverse.top(universe, s.data.regions, s.traffic.regionZipf, s.traffic.comboZipf, s.warmStays)
    }

    /** 5단계: 상위 조합을 `seen:stays`에 넣고 `warmup` 동안 기다린다. */
    fun warm(s: Scenario) {
        val now = pause.nowMs()
        val today = Instant.ofEpochMilli(now).atZone(ZoneOffset.UTC).toLocalDate()
        val targets = warmTargets(s, today)
        if (targets.isNotEmpty()) {
            val args = targets.flatMap { (region, stay) -> listOf(now.toString(), "$region|${stay.key}") }
            val r = commands.run(compose("exec", "-T", "redis", "redis-cli", "ZADD", "seen:stays") + args)
            if (r.exitCode != 0) throw LabRunException("seen:stays에 넣지 못함(${r.exitCode}): ${r.output.takeLast(500)}")
        }
        pause.sleep(s.warmupMs)
    }

    /** k6에 넘길 환경 변수. `demandToBudget`면 계산선의 식으로 `listRps`를 구한다. */
    fun loadEnv(s: Scenario, limits: Collection<SupplierLimit>, shares: Collection<Double> = emptyList()): Map<String, String> {
        val t = s.traffic
        val model = s.legacy(shares)
        val listRps = t.listRps ?: Theory.listRpsFor(
            t.demandToBudget!!, limits, t.scrollMean, t.checkoutRatio, model,
            t.detailRatio, t.dwellMeanMs / 1000.0, t.repollMs / 1000.0, t.partnerRatio,
        )
        val stage1 = mapOf(
            "BASE_URL" to endpoints.app, "SEED" to s.seed.toString(), "PROPERTIES" to s.data.properties.toString(),
            "REGIONS" to s.data.regions.toString(), "LIST_RPS" to listRps.toString(), "SHAPE" to t.shape,
            "REGION_ZIPF" to t.regionZipf.toString(), "COMBO_ZIPF" to t.comboZipf.toString(),
            "STAY_UNIVERSE" to t.stayUniverse.toString(), "SCROLL_MEAN" to t.scrollMean.toString(),
            "CHECKOUT_RATIO" to t.checkoutRatio.toString(), "DURATION" to s.duration,
        )
        // 2단계 변수(08 문서 3.1). 기본값이면 부하 스크립트는 1단계와 똑같이 돈다
        val stage2 = mapOf(
            "DETAIL_RATIO" to t.detailRatio.toString(), "DWELL_MEAN" to t.dwellMean, "REPOLL" to t.repoll,
            "PARTNER_RATIO" to t.partnerRatio.toString(), "FILTER_CHANGE_RATIO" to t.filterChangeRatio.toString(),
            "SCROLL_DIST" to t.scrollDist,
        )
        val detailOnly = t.detailOnly?.let { d ->
            if (d.rps > 0) mapOf("DETAIL_ONLY_RPS" to d.rps.toString(), "DETAIL_ONLY_SHAPE" to d.effectiveShape, "DETAIL_ONLY_TARGET" to d.target)
            else mapOf("DETAIL_ONLY_USERS" to d.users.toString(), "DETAIL_ONLY_TARGET" to d.target)
        }.orEmpty()
        val subRegion = t.subRegionMax?.let { mapOf("SUB_REGION_MAX" to it.toString()) }.orEmpty()
        return stage1 + stage2 + detailOnly + subRegion
    }

    /** 6단계: k6를 띄우고, `faults`를 정해진 시각(부하 시작 기준)에 건다. k6가 끝나면 돌아온다. */
    fun runLoad(s: Scenario, limits: Collection<SupplierLimit>, resultsDir: Path, shares: Collection<Double> = emptyList()): LoadWindow {
        val env = loadEnv(s, limits, shares)
        val command = listOf("k6", "run", "--summary-export", resultsDir.resolve("k6-summary.json").toString()) +
            env.flatMap { (k, v) -> listOf("-e", "$k=$v") } + "load/browse.js"
        val start = pause.nowMs()
        val process = commands.start(command)
        val pending = s.faults.sortedBy { it.atMs }.toMutableList()
        try {
            // 다음 장애 시각까지 기다린다. k6가 먼저 끝나면 남은 장애는 적용하지 않는다.
            while (pending.isNotEmpty()) {
                val wait = pending.first().atMs - (pause.nowMs() - start)
                if (wait > 0 && process.waitFor(wait)) break
                val f = pending.removeFirst()
                admin.chaos(f.supplier, f.set)
            }
            if (pending.isNotEmpty()) log("[lab] k6가 먼저 끝나 적용하지 못한 장애: ${pending.map { "${it.at} ${it.supplier} ${it.set}" }}")
        } catch (e: Exception) {
            // 장애 주입이 실패하면 k6를 남겨 두지 않는다(compose를 내려도 호스트의 k6는 멈추지 않는다)
            process.destroy()
            throw e
        }
        val code = process.waitFor()
        if (code != 0) throw LabRunException("k6가 비정상 종료함: $code")
        return LoadWindow(start, pause.nowMs())
    }

    /** 7단계: 30초 기다린 뒤 지표, 대조용 기록, (k6 요약은 6단계가 이미 파일로 남겼다)을 모은다. */
    fun collect(s: Scenario, window: LoadWindow, settleMs: Long = 30_000, i3: I3Plan? = null): Collected {
        // k6가 끝나자마자(기다리기 전) `seen:stays`와 `demand:`를 읽는다. 기다리는 동안 수요가 감쇠하고 일정이 바뀐다.
        val snapshot = readRedisSnapshot()
        pause.sleep(settleMs)
        val collectedAt = pause.nowMs()
        val bounds = BucketBounds(detailWaitCapMs = s.detail?.waitCapMs ?: 1_000)
        val metrics = MetricsCollector(prometheus).collect(
            window.startMs, window.endMs, outageRanges(s, window), collectedAt, burstWindows(s, window), bounds, i3,
        )
        // --keep으로 스택을 재사용하면 토픽에 이전 실행의 기록이 남아 있다. 이번 실행 구간의 기록만 쓴다.
        return Collected(
            metrics, AuditLog.inWindow(auditSource.readAll(), window.startMs, collectedAt),
            snapshot.getOrNull(), snapshot.exceptionOrNull()?.message,
        )
    }

    /**
     * Redis의 `seen:stays`와 조합마다 `demand:{<stayKey>}`를 `redis-cli`로 읽는다(08 문서 6.1). 읽지 못하면 실패를 돌려준다.
     * 이론 한계는 값이 null이 될 뿐, 다른 측정과 판정은 그대로다.
     */
    fun readRedisSnapshot(): Result<RedisSnapshot> = runCatching {
        fun redis(vararg args: String): List<String> {
            val r = commands.run(compose("exec", "-T", "redis", "redis-cli") + args)
            if (r.exitCode != 0) throw LabRunException("redis-cli ${args.joinToString(" ")} 실패(${r.exitCode}): ${r.output.takeLast(300)}")
            return r.output.lines().filter { it.isNotBlank() }
        }
        val seen = redis("ZRANGE", "seen:stays", "0", "-1")
        val demand = seen.map { it.substringAfter('|') }.distinct().associateWith { stayKey ->
            // HGETALL은 필드와 값을 번갈아 한 줄씩 준다
            redis("HGETALL", "demand:{$stayKey}").chunked(2).filter { it.size == 2 }.associate { it[0] to it[1] }
        }
        RedisSnapshot(seen, demand)
    }

    /** 버스트의 평상시 구간과 유지 구간(절대 시각). `traffic.shape`이 burst가 아니면 null. */
    fun burstWindows(s: Scenario, window: LoadWindow): BurstWindows? =
        BurstShape.windowsSec(s.burstShape, s.durationMs / 1000)?.let { w ->
            fun abs(r: LongRange) = (window.startMs + r.first * 1000)..(window.startMs + r.last * 1000)
            BurstWindows(abs(w.baseline), abs(w.hold))
        }

    /** `outage`를 켠 `faults`마다 그 구간(절대 시각). 같은 공급사의 다음 `outage: false`까지, 없으면 부하 끝까지. */
    fun outageRanges(s: Scenario, window: LoadWindow): List<LongRange> =
        s.faults.filter { it.set["outage"] == true }.sortedBy { it.atMs }.map { on ->
            val off = s.faults.filter { it.supplier == on.supplier && it.set["outage"] == false && it.atMs > on.atMs }.minByOrNull { it.atMs }
            (window.startMs + on.atMs)..(if (off != null) window.startMs + off.atMs else window.endMs)
        }

    /** 9단계: Compose를 내린다. */
    fun teardown() {
        val r = commands.run(compose("down", "-v"))
        if (r.exitCode != 0) throw LabRunException("compose down 실패(${r.exitCode}): ${r.output.takeLast(500)}")
    }

    fun parseAudit(lines: List<String>): AuditLog = AuditLog.parse(lines.asSequence())

    companion object {
        /** 앱이 여러 대일 때의 힙(08 문서 5절). 한 대면 넘기지 않아 `app.Dockerfile`의 기본값이 쓰인다. */
        const val REPLICAS_APP_JAVA_OPTS = "-Xmx1g"

        fun appJavaOpts(s: Scenario): String? = if (s.replicaCount >= 2) REPLICAS_APP_JAVA_OPTS else null
    }
}
