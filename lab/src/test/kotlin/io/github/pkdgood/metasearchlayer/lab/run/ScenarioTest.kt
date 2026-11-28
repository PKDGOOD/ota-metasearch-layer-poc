package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

class ScenarioTest {
    private val valid = Files.readString(Path.of("../scenarios/relaxed.yaml"))

    @Test
    fun `scenarios relaxed yaml은 08 문서의 예대로 읽힌다`() {
        val s = Scenario.parse(valid)

        assertThat(s.name).isEqualTo("relaxed")
        assertThat(s.seed).isEqualTo(20261129)
        assertThat(s.data).isEqualTo(DataSpec(20000, 40, 180, 0.2))
        assertThat(s.suppliers).containsExactly("S1")
        assertThat(s.traffic.demandToBudget).isEqualTo(0.5)
        assertThat(s.traffic.listRps).isNull()
        assertThat(s.legacyModel).isEqualTo(LegacyModelSpec(2.0, 0.7))
        assertThat(s.warmStays).isEqualTo(20)
        assertThat(s.warmupMs).isEqualTo(120_000)
        assertThat(s.durationMs).isEqualTo(600_000)
        assertThat(s.assert).containsExactly("I1", "I2", "I4", "Q1", "Q2", "Q3")
        assertThat(s.faults).isEmpty()
    }

    @Test
    fun `M7 모르는 필드가 있으면 오류로 끝난다`() {
        val yaml = valid.replace("warmStays: 20", "warmStays: 20\nwarmStayz: 3")

        assertThatThrownBy { Scenario.parse(yaml) }.isInstanceOf(ScenarioException::class.java).hasMessageContaining("warmStayz")
    }

    @Test
    fun `중첩된 곳의 모르는 필드도 오류다`() {
        assertThatThrownBy { Scenario.parse(valid.replace("shape: constant", "shape: constant\n  burst: 3")) }
            .isInstanceOf(ScenarioException::class.java)
    }

    @Test
    fun `demandToBudget와 listRps를 함께 주면 오류다`() {
        val yaml = valid.replace("demandToBudget: 0.5", "demandToBudget: 0.5\n  listRps: 2")

        assertThatThrownBy { Scenario.parse(yaml) }.isInstanceOf(ScenarioException::class.java).hasMessageContaining("함께")
    }

    @Test
    fun `listRps만 줘도 읽힌다`() {
        val s = Scenario.parse(valid.replace("demandToBudget: 0.5", "listRps: 2"))

        assertThat(s.traffic.listRps).isEqualTo(2.0)
    }

    @Test
    fun `모르는 판정 항목, 틀린 시간, 없는 공급사의 장애는 오류다`() {
        assertThatThrownBy { Scenario.parse(valid.replace("[I1, I2, I4, Q1, Q2, Q3]", "[I1, X9]")) }.isInstanceOf(ScenarioException::class.java)
        assertThatThrownBy { Scenario.parse(valid.replace("warmup: 2m", "warmup: soon")) }.isInstanceOf(ScenarioException::class.java)
        assertThatThrownBy { Scenario.parse(valid.replace("faults: []", "faults:\n  - { at: 4m, supplier: S9, set: { outage: true } }")) }
            .isInstanceOf(ScenarioException::class.java)
    }

    @Test
    fun `YAML이 아니거나 필수 필드가 없으면 오류다`() {
        assertThatThrownBy { Scenario.parse("name: x") }.isInstanceOf(ScenarioException::class.java)
        assertThatThrownBy { Scenario.parse(": : :") }.isInstanceOf(ScenarioException::class.java)
    }

    @Test
    fun `공급사 프로필에서 한도를 읽고 limitPermits로 덮어쓸 수 있다`() {
        val dir = Path.of("../deploy/suppliers")

        val base = SupplierProfile.load(dir, "S1")
        val over = SupplierProfile.load(dir, "S1", mapOf("limitPermits" to 100))

        assertThat(base.limit.permits).isEqualTo(600)
        assertThat(base.limit.perSecond).isEqualTo(10.0)
        assertThat(over.limit.permits).isEqualTo(100)
        assertThatThrownBy { SupplierProfile.load(dir, "S9") }.isInstanceOf(ScenarioException::class.java)
    }

    @Test
    fun `조합 후보는 load lib js와 같은 알고리즘으로 같은 값을 만든다`() {
        // node로 load/lib.js의 buildStayUniverse(20261129, 5, 2026-11-29)를 돌린 값
        val expected = listOf(
            StayCandidate(LocalDate.parse("2026-12-31"), 3, 3, 0),
            StayCandidate(LocalDate.parse("2027-01-01"), 2, 3, 0),
            StayCandidate(LocalDate.parse("2026-12-01"), 3, 3, 0),
            StayCandidate(LocalDate.parse("2026-12-12"), 3, 2, 0),
            StayCandidate(LocalDate.parse("2027-01-19"), 2, 3, 0),
        )

        assertThat(StayUniverse.build(20261129, 5, LocalDate.parse("2026-11-29"))).isEqualTo(expected)
    }

    @Test
    fun `미리 넣을 조합은 편중 가중치가 큰 순서로 고르고 지역 ID는 0으로 채운다`() {
        val universe = StayUniverse.build(1, 10, LocalDate.parse("2026-11-29"))

        val top = StayUniverse.top(universe, regions = 40, regionZipf = 1.0, comboZipf = 1.2, count = 3)

        assertThat(top.map { it.first }).containsExactly("rg000", "rg001", "rg000")
        assertThat(top[0].second).isEqualTo(universe[0])
        assertThat(top[1].second).isEqualTo(universe[0])
        assertThat(top[2].second).isEqualTo(universe[1])
        assertThat(StayUniverse.regionId(7)).isEqualTo("rg007")
        assertThat(StayUniverse.regionId(1234)).isEqualTo("rg1234")
    }
}
