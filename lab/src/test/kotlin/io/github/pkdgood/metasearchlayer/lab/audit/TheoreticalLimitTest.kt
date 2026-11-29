package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.policy.PolicyTarget
import io.github.pkdgood.metasearchlayer.core.policy.SyncPolicy
import io.github.pkdgood.metasearchlayer.core.seed.LosRule
import io.github.pkdgood.metasearchlayer.core.seed.SeedCatalog
import io.github.pkdgood.metasearchlayer.core.seed.SeedConfig
import io.github.pkdgood.metasearchlayer.core.seed.SeedPricing
import io.github.pkdgood.metasearchlayer.core.seed.SupplierSeed
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test

/**
 * 이론 한계(08 문서 6.1). 정책 구현(`core.policy`)은 WP POLICY가 넣으므로 여기서는 07 문서 E1의 손 계산 ρ를 그대로 내는 가짜 정책을 쓴다.
 * 이 테스트가 확인하는 것은 정책이 아니라 `F`의 계산(수요 가중, `Δ = 0`인 대상 처리)이다.
 */
class TheoreticalLimitTest {
    /** 07 문서 E1: (μ, Δ) = A(4, 1), B(1, 1), C(9, 4), D(1, 9). 시간 단위 */
    private val e1 = listOf(PolicyTarget(4.0, 1.0), PolicyTarget(1.0, 1.0), PolicyTarget(9.0, 4.0), PolicyTarget(1.0, 9.0))

    private fun fixed(name: String, rho: DoubleArray) = object : SyncPolicy {
        val seen = mutableListOf<Int>()
        override val name = name
        override fun rates(targets: List<PolicyTarget>, observationsPerSec: Double, maxRate: Double): DoubleArray {
            seen += targets.size
            return rho
        }
    }

    private val lookup = PolicyLookup { name ->
        when (name) {
            "binary-optimal" -> fixed(name, doubleArrayOf(3.0, 1.0, 8.0, 0.0))
            "harmonic-optimal" -> fixed(name, doubleArrayOf(3.0, 1.0, 7.0, 1.0))
            "uniform" -> fixed(name, doubleArrayOf(3.0, 3.0, 3.0, 3.0))
            else -> error(name)
        }
    }

    @Test
    fun `M29 E1의 대상 넷에서 binary-optimal은 0점6333이고 uniform은 0점5238이다`() {
        val limit = TheoreticalLimit.compute(mapOf("S1" to SupplierTargets(e1, 12.0)), lookup, "uniform", maxRate = 1_000.0)

        assertThat(limit.binaryOptimal).isCloseTo(0.6333, Offset.offset(0.0001))
        assertThat(limit.running).isCloseTo(0.5238, Offset.offset(0.0001))
        assertThat(limit.note).isNull()
        assertThat(limit.targets.getValue("S1").snapshot).isEqualTo(4)
    }

    @Test
    fun `M30a Δ가 0인 대상은 정책 입력에서 빼고 신선도 1로 따로 더한다`() {
        val withZero = e1 + PolicyTarget(2.0, 0.0)
        val binary = fixed("binary-optimal", doubleArrayOf(3.0, 1.0, 8.0, 0.0))
        val lookup = PolicyLookup { if (it == "binary-optimal") binary else if (it == "harmonic-optimal") fixed(it, doubleArrayOf(3.0, 1.0, 7.0, 1.0)) else fixed(it, doubleArrayOf(3.0, 3.0, 3.0, 3.0)) }

        val limit = TheoreticalLimit.compute(mapOf("S1" to SupplierTargets(withZero, 12.0)), lookup, "uniform", 1_000.0)

        assertThat(binary.seen).containsExactly(4)
        assertThat(limit.binaryOptimal).isCloseTo((0.6333 * 15 + 2) / 17, Offset.offset(0.0001))
        assertThat(limit.binaryOptimal!!.isNaN()).isFalse()
        assertThat(limit.targets.getValue("S1").snapshot).isEqualTo(5)
    }

    @Test
    fun `대상의 신선도는 주기적 갱신 식이고 Δ가 0인 대상은 1이다`() {
        // N = 2, R = 1 -> T = 2. Δ = 0.5면 x = 1, f = 1 - e^-1. Δ = 0이면 1
        val inputs = mapOf("S1" to SupplierTargets(listOf(PolicyTarget(1.0, 0.5), PolicyTarget(1.0, 0.0)), 1.0))

        val f = TheoreticalLimit.freshness(inputs, minPeriodMs = 100)

        assertThat(f).isCloseTo(((1 - Math.exp(-1.0)) + 1.0) / 2, Offset.offset(1e-9))
    }

    @Test
    fun `한 바퀴 시간은 최소 주기보다 짧아지지 않는다`() {
        // N = 1, R = 100 -> N/R = 0.01초지만 min-period 1초가 하한이라 T = 1
        val inputs = mapOf("S1" to SupplierTargets(listOf(PolicyTarget(1.0, 1.0)), 100.0))

        assertThat(TheoreticalLimit.freshness(inputs, minPeriodMs = 1_000)).isCloseTo(1 - Math.exp(-1.0), Offset.offset(1e-9))
    }

    @Test
    fun `M31 초당 관측 수나 수요를 구하지 못하면 값은 null이고 이유가 note에 남는다`() {
        val noRate = TheoreticalLimit.compute(mapOf("S1" to SupplierTargets(e1, 0.0)), lookup, "uniform", 1_000.0)
        val noTargets = TheoreticalLimit.compute(emptyMap(), lookup, "uniform", 1_000.0)

        assertThat(noRate.binaryOptimal).isNull()
        assertThat(noRate.note).contains("R")
        assertThat(noTargets.running).isNull()
        assertThat(TheoreticalLimit.unavailable("seen:stays를 읽지 못함").note).isEqualTo("seen:stays를 읽지 못함")
    }

    // ---- 입력: 정답 쪽 변경 모델 ----

    private val catalog = SeedCatalog(SeedConfig(seed = 7, properties = 60, regions = 2, suppliers = listOf(SupplierSeed(SupplierId("S1"), 1.0))))

    @Test
    fun `M30 Δ는 단위당 빈도 곱하기 팔 수 있는 옵션과 객실 수 곱하기 박수를 3600으로 나눈 값이고 정원을 넘는 옵션은 세지 않는다`() {
        val property = catalog.propertiesInRegion(RegionId("rg000")).first { p ->
            catalog.rooms(p.id).flatMap { it.options }.let { opts -> opts.any { it.capacity < 4 } && opts.any { it.capacity >= 4 } }
        }
        val stay = StayQuery.parse("2027-01-10:2:2-2")
        val sellable = catalog.rooms(property.id).flatMap { it.options }.filter { it.capacity >= 4 }
        val expectedUnits = sellable.size + sellable.map { it.roomTypeId }.distinct().size

        val delta = ChangeModel.delta(catalog, property, stay, baseRatePerHour = 0.05, skew = 1.0)

        assertThat(delta).isCloseTo(SeedPricing.changeRatePerHour(0.05, property.rank, 1.0) * expectedUnits * 2 / 3600.0, Offset.offset(1e-12))
        assertThat(expectedUnits).isLessThan(catalog.rooms(property.id).sumOf { it.options.size + 1 })
    }

    @Test
    fun `팔 수 있는 옵션이 없는 조합은 Δ가 0이고 1박 조회는 최소 2박 옵션을 세지 않는다`() {
        val property = catalog.propertiesInRegion(RegionId("rg000")).first()
        val nobody = StayQuery.parse("2027-01-10:2:8-0")

        assertThat(ChangeModel.delta(catalog, property, nobody, 0.05, 1.0)).isEqualTo(0.0)

        val withMin2 = catalog.propertiesInRegion(RegionId("rg000")).first { p ->
            catalog.rooms(p.id).flatMap { it.options }.any { it.losRule == LosRule.MIN_2_NIGHTS }
        }
        val one = ChangeModel.delta(catalog, withMin2, StayQuery.parse("2027-01-10:1:2-0"), 0.05, 0.0)
        val two = ChangeModel.delta(catalog, withMin2, StayQuery.parse("2027-01-10:2:2-0"), 0.05, 0.0)
        assertThat(one * 2).isLessThan(two)
    }

    @Test
    fun `skew가 0이면 순위와 무관하게 같은 단위당 빈도를 쓴다`() {
        val ps = catalog.propertiesInRegion(RegionId("rg000"))
        val stay = StayQuery.parse("2027-01-10:1:2-0")
        val perUnit = ps.map { p ->
            val d = ChangeModel.delta(catalog, p, stay, 0.05, 0.0)
            val sellable = catalog.rooms(p.id).flatMap { it.options }.filter { it.capacity >= 2 && it.losRule != LosRule.MIN_2_NIGHTS }
            if (sellable.isEmpty()) null else d * 3600 / (sellable.size + sellable.map { it.roomTypeId }.distinct().size)
        }.filterNotNull()

        assertThat(perUnit).allSatisfy { assertThat(it).isCloseTo(0.05, Offset.offset(1e-12)) }
    }

    @Test
    fun `실행 중 변경 배수가 바뀌면 부하 구간의 시간 가중 평균을 쓴다`() {
        assertThat(ChangeModel.weightedMultiplier(1.0, emptyList(), 600_000)).isEqualTo(1.0)
        assertThat(ChangeModel.weightedMultiplier(1.0, listOf(300_000L to 3.0), 600_000)).isEqualTo(2.0)
        assertThat(ChangeModel.weightedMultiplier(1.0, listOf(200_000L to 4.0, 400_000L to 1.0), 600_000)).isCloseTo(2.0, Offset.offset(1e-9))
    }

    // ---- 입력: Redis 스냅샷 ----

    @Test
    fun `스냅샷의 수요는 숙소 몫에 지역 몫을 숙소 수로 나눠 더하고 반감기로 줄인다`() {
        val region = RegionId("rg000")
        val first = catalog.propertiesInRegion(region).first()
        val n = catalog.regionSize(region)
        val stayKey = "2027-01-10:2:2-0"
        val halfLife = 1_800_000L
        // 기준 시각이 반감기 한 번 전인 값 4(숙소)와 2(지역). 한 번 줄면 2와 1
        val snapshot = RedisSnapshot.parse(
            """{"seenStays":["rg000|$stayKey"],"demand":{"$stayKey":{"p:${first.id.value}":"4|0","r:rg000":"2|0"}}}""",
        )

        val out = TheoryInputs(catalog, halfLife, skew = 1.0).build(snapshot, mapOf("S1" to 0.05), atMs = halfLife)

        val targets = out.getValue("S1")
        assertThat(targets).hasSize(catalog.propertiesInRegion(region).count { SupplierId("S1") in it.suppliers })
        assertThat(targets.maxOf { it.demand }).isCloseTo(2.0 + 1.0 / n, Offset.offset(1e-9))
        assertThat(targets.minOf { it.demand }).isCloseTo(1.0 / n, Offset.offset(1e-9))
    }

    @Test
    fun `seen stays 항목 형식이 틀리면 오류로 끝난다`() {
        val snapshot = RedisSnapshot(listOf("rg000"), emptyMap())

        org.assertj.core.api.Assertions.assertThatThrownBy { TheoryInputs(catalog, 1_000, 1.0).build(snapshot, mapOf("S1" to 0.05), 0) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }
}
