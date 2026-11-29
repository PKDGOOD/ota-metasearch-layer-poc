package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget
import io.github.pkdgood.metasearchlayer.core.policy.SyncPolicy
import io.github.pkdgood.metasearchlayer.core.seed.LosRule
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import tools.jackson.databind.json.JsonMapper
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/** 정책 이름에서 구현을 얻는 곳. 구현은 `core.policy`에 있고(WP POLICY), 이 계산은 그것을 그대로 쓴다. */
fun interface PolicyLookup {
    fun byName(name: String): SyncPolicy
}

/** 공급사 하나의 정책 입력. `gaugeTargets`는 앱 지표 `metasearchlayer_sync_targets`의 마지막 값(보고용). */
data class SupplierTargets(
    val targets: List<PolicyTarget>,
    val observationsPerSec: Double,
    val gaugeTargets: Double? = null,
)

data class TargetCounts(val snapshot: Int, val gauge: Double?)

/** `summary.json`의 `theoreticalLimit`과 1단계 값 `theoreticalFreshness`(08 문서 6.1). 구할 수 없으면 값은 null이고 `note`에 이유. */
data class TheoreticalLimit(
    val binaryOptimal: Double?,
    val harmonicOptimal: Double?,
    val running: Double?,
    val targets: Map<String, TargetCounts>,
    val observationsPerSec: Map<String, Double>,
    val note: String?,
    val freshness: Double?,
) {
    companion object {
        fun unavailable(note: String) = TheoreticalLimit(null, null, null, emptyMap(), emptyMap(), note, null)

        /**
         * 공급사마다 따로 정책의 ρ를 풀고 같은 목적함수 `F`로 잰다. `Δ = 0`인 대상은 정책 입력에서 빼고 신선도 1로 따로 더한다.
         * `maxRate`는 `1000 ÷ min-period-ms`.
         */
        fun compute(
            inputs: Map<String, SupplierTargets>,
            policies: PolicyLookup,
            runningPolicy: String,
            maxRate: Double,
        ): TheoreticalLimit {
            val counts = inputs.mapValues { (_, v) -> TargetCounts(v.targets.size, v.gaugeTargets) }
            val rates = inputs.mapValues { it.value.observationsPerSec }
            val demand = inputs.values.sumOf { s -> s.targets.sumOf { it.demand } }
            if (inputs.isEmpty() || demand <= 0) return unavailable("수요가 있는 대상이 없음").copy(targets = counts, observationsPerSec = rates)
            val bad = inputs.filterValues { it.targets.isNotEmpty() && it.observationsPerSec <= 0 }.keys
            if (bad.isNotEmpty()) return unavailable("초당 관측 수 R을 구하지 못함: $bad").copy(targets = counts, observationsPerSec = rates)

            fun f(policy: SyncPolicy): Double {
                var sum = 0.0
                for (s in inputs.values) {
                    val moving = s.targets.filter { it.changeRate > 0 }
                    sum += s.targets.filter { it.changeRate <= 0 }.sumOf { it.demand }
                    if (moving.isEmpty()) continue
                    val rho = policy.rates(moving, s.observationsPerSec, maxRate)
                    moving.forEachIndexed { i, t -> sum += t.demand * rho[i] / (rho[i] + t.changeRate) }
                }
                return sum / demand
            }
            return TheoreticalLimit(
                binaryOptimal = f(policies.byName("binary-optimal")),
                harmonicOptimal = f(policies.byName("harmonic-optimal")),
                running = f(policies.byName(runningPolicy)),
                targets = counts, observationsPerSec = rates, note = null,
                freshness = freshness(inputs, minPeriodMs = (1000 / maxRate).toLong()),
            )
        }

        /**
         * `uniform`의 주기적 갱신 식을 대상마다 적용한 단순 평균. `T_s = max(N_s ÷ R_s, min-period-ms ÷ 1000)`,
         * `f_i = (1 − exp(−Δ_i T_s)) ÷ (Δ_i T_s)`(`Δ_i = 0`이면 1).
         */
        fun freshness(inputs: Map<String, SupplierTargets>, minPeriodMs: Long): Double? {
            val n = inputs.values.sumOf { it.targets.size }
            if (n == 0) return null
            var sum = 0.0
            for (s in inputs.values) {
                if (s.targets.isEmpty()) continue
                if (s.observationsPerSec <= 0) return null
                val t = max(s.targets.size / s.observationsPerSec, minPeriodMs / 1000.0)
                for (target in s.targets) {
                    val x = target.changeRate * t
                    sum += if (x == 0.0) 1.0 else (1 - exp(-x)) / x
                }
            }
            return sum / n
        }
    }
}

/** 정답 쪽 변경 모델에서 대상의 변경 빈도 Δ를 구한다(08 문서 6.1). 앱의 추정이 아니라 mock이 실제로 따르는 규칙이다. */
object ChangeModel {
    /**
     * `Δ_i = 단위당 빈도(숙소 순위) × (그 조합에서 팔 수 있는 옵션 수 + 그 옵션들의 객실 수) × 박수 ÷ 3600`(초당).
     * 팔 수 있는 옵션은 정원과 박수 규칙으로 거른다. 하나도 없으면 0.
     * @param baseRatePerHour 프로필의 `changeRatePerHour × changeRateMultiplier`
     */
    fun delta(catalog: SeedCatalog, property: PropertyInfo, stay: StayQuery, baseRatePerHour: Double, skew: Double): Double {
        val party = stay.occupancy.adults + stay.occupancy.children
        val sellable = catalog.rooms(property.id).flatMap { it.options }
            .filter { it.capacity >= party && !(it.losRule == LosRule.MIN_2_NIGHTS && stay.nights < 2) }
        if (sellable.isEmpty()) return 0.0
        val units = sellable.size + sellable.map { it.roomTypeId }.distinct().size
        return SeedPricing.changeRatePerHour(baseRatePerHour, property.rank, skew) * units * stay.nights / 3600.0
    }

    /** 실행 중 `changeRateMultiplier`가 `(시각 ms, 값)`으로 바뀌면 부하 구간의 시간 가중 평균. 시각은 부하 시작을 0으로 한다. */
    fun weightedMultiplier(initial: Double, changes: List<Pair<Long, Double>>, durationMs: Long): Double {
        if (durationMs <= 0) return initial
        var value = initial
        var last = 0L
        var acc = 0.0
        for ((at, v) in changes.sortedBy { it.first }.filter { it.first in 0..durationMs }) {
            acc += value * (at - last)
            value = v
            last = at
        }
        acc += value * (durationMs - last)
        return acc / durationMs
    }
}

/** 부하가 끝난 직후 Redis에서 읽은 `seen:stays`와 `demand:` 키의 원본(08 문서 5절, 6.1). */
data class RedisSnapshot(
    /** `"<regionId>|<stayKey>"` */
    val seenStays: List<String>,
    /** `<stayKey>` -> (필드 -> `"<값>|<기준 시각 ms>"`) */
    val demand: Map<String, Map<String, String>>,
) {
    companion object {
        private val mapper = JsonMapper.builder().build()

        fun parse(json: String): RedisSnapshot {
            val root = mapper.readTree(json)
            val seen = root.get("seenStays").values().map { it.asString() }
            val demand = root.get("demand").properties().associate { (stay, fields) ->
                stay to fields.properties().associate { it.key to it.value.asString() }
            }
            return RedisSnapshot(seen, demand)
        }
    }
}

/** 스냅샷과 카탈로그에서 공급사별 정책 입력(μ, Δ)을 만든다(08 문서 6.1의 입력 표). */
class TheoryInputs(
    private val catalog: SeedCatalog,
    private val halfLifeMs: Long,
    private val skew: Double,
) {
    /**
     * @param baseRatePerHour 공급사 -> 프로필의 `changeRatePerHour × changeRateMultiplier`
     * @param atMs 수요를 감쇠시켜 맞출 시각(모든 필드에 같게). 정책은 μ의 상수배에 무관하므로 결과를 바꾸지 않는다
     */
    fun build(snapshot: RedisSnapshot, baseRatePerHour: Map<String, Double>, atMs: Long): Map<String, List<PolicyTarget>> {
        val out = baseRatePerHour.keys.associateWith { mutableListOf<PolicyTarget>() }
        for (entry in snapshot.seenStays) {
            val (region, stayKey) = entry.split("|", limit = 2).also { require(it.size == 2) { "seen:stays 항목 형식이 아님: $entry" } }
            val stay = StayQuery.parse(stayKey)
            val fields = snapshot.demand[stayKey].orEmpty()
            val properties = catalog.propertiesInRegion(RegionId(region))
            if (properties.isEmpty()) continue
            val regionShare = decayed(fields["r:$region"], atMs) / catalog.regionSize(RegionId(region))
            for (p in properties) {
                val mu = decayed(fields["p:${p.id.value}"], atMs) + regionShare
                for (s in p.suppliers) {
                    val base = baseRatePerHour[s.value] ?: continue
                    out.getValue(s.value) += PolicyTarget(mu, ChangeModel.delta(catalog, p, stay, base, skew))
                }
            }
        }
        return out
    }

    /** `"<값>|<기준 시각 ms>"`을 `atMs`까지 반감기로 줄인 값. 없으면 0. 기준 시각이 `atMs`보다 늦으면 줄이지 않는다. */
    private fun decayed(field: String?, atMs: Long): Double {
        if (field == null) return 0.0
        val (value, ref) = field.split("|").let { it[0].toDouble() to it[1].toLong() }
        return if (atMs <= ref) value else value * 2.0.pow(-(atMs - ref).toDouble() / halfLifeMs)
    }
}
