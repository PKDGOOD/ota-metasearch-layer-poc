package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.SupplierLimit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/** 2단계 실험 설정과 k6로 넘기는 값(08 문서 4.1, 4.2) */
class Stage2ScenarioTest {
    /** 08 문서 4.2의 공통 바탕 */
    private val base = """
        name: stage2-base
        seed: 20261129
        data: { properties: 5000, regions: 10, days: 180, losRuleRatio: 0.2 }
        suppliers: [S1, S2]
        traffic:
          demandToBudget: 1
          shape: constant
          regionZipf: 1.0
          comboZipf: 1.2
          stayUniverse: 50
          scrollMean: 3
          checkoutRatio: 0.01
          detailRatio: 0.1
          dwellMean: 2m
          repoll: 30s
          partnerRatio: 0.1
        legacyModel: { callsPerListPage: 2, callsPerDetail: auto, callsPerPartnerRequest: 1, cacheHit: 0.7 }
        prices: { skew: 1.0 }
        sync: { policy: harmonic-optimal, packing: true }
        warmStays: 20
        warmup: 2m
        duration: 15m
        storeMemoryCapMb: 512
        assert: [I1, I2, I4, Q1, Q2, Q3, U1, U2, U4]
    """.trimIndent()

    private fun fails(yaml: String) = assertThatThrownBy { Scenario.parse(yaml) }.isInstanceOf(ScenarioException::class.java)

    @Test
    fun `4점2의 바탕 설정이 읽히고 2단계 필드가 들어온다`() {
        val s = Scenario.parse(base)

        assertThat(s.traffic.detailRatio).isEqualTo(0.1)
        assertThat(s.traffic.dwellMeanMs).isEqualTo(120_000)
        assertThat(s.traffic.repollMs).isEqualTo(30_000)
        assertThat(s.traffic.partnerRatio).isEqualTo(0.1)
        assertThat(s.legacyModel.callsPerDetail).isEqualTo("auto")
        assertThat(s.sync.policy).isEqualTo("harmonic-optimal")
        assertThat(s.assert).contains("U1", "U2", "U4")
    }

    @Test
    fun `M33 sync policy는 다섯 이름을 모두 읽고 모르는 이름은 종료 코드 2의 오류다`() {
        listOf("uniform", "change-proportional", "demand-only", "binary-optimal", "harmonic-optimal").forEach {
            assertThat(Scenario.parse(base.replace("harmonic-optimal", it)).sync.policy).isEqualTo(it)
        }

        fails(base.replace("harmonic-optimal", "optimal"))
    }

    @Test
    fun `M34 detailRatio가 checkoutRatio보다 작으면 오류다`() {
        fails(base.replace("checkoutRatio: 0.01", "checkoutRatio: 0.2"))
        assertThat(Scenario.parse(base.replace("checkoutRatio: 0.01", "checkoutRatio: 0.1")).traffic.checkoutRatio).isEqualTo(0.1)
    }

    @Test
    fun `M35 U1이 있는데 detailRatio가 0이면 오류다`() {
        fails(base.replace("detailRatio: 0.1", "detailRatio: 0"))
        fails(base.replace("[I1, I2, I4, Q1, Q2, Q3, U1, U2, U4]", "[U4]").replace("detailRatio: 0.1", "detailRatio: 0"))
        assertThat(Scenario.parse(base.replace("[I1, I2, I4, Q1, Q2, Q3, U1, U2, U4]", "[I1, N1]").replace("detailRatio: 0.1", "detailRatio: 0")).assert)
            .containsExactly("I1", "N1")
    }

    @Test
    fun `M36 shape가 둘 다 burst이거나 detailOnly에 rps와 users를 함께 주면 오류다`() {
        val burst = base.replace("shape: constant", "shape: burst:100:10:300")

        fails(burst.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { rps: 1, shape: \"burst:50:10:60\" }"))
        fails(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { rps: 1, users: 5 }"))
        fails(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { users: 5, shape: constant }"))
        fails(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { target: spread }"))
    }

    @Test
    fun `detailOnly는 rps나 users 중 하나만 주면 읽히고 burst는 한쪽만 있을 수 있다`() {
        val rps = base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { rps: 1, shape: \"burst:100:10:300\", target: hot }")
        val users = base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailOnly: { users: 1000, target: hot }")

        assertThat(Scenario.parse(rps).burstShape).isEqualTo("burst:100:10:300")
        assertThat(Scenario.parse(users).traffic.detailOnly?.users).isEqualTo(1000)
        assertThat(Scenario.parse(base.replace("shape: constant", "shape: burst:10:5:20")).burstShape).isEqualTo("burst:10:5:20")
    }

    @Test
    fun `범위를 벗어난 2단계 값은 오류다`() {
        fails(base.replace("dwellMean: 2m", "dwellMean: 500ms"))
        fails(base.replace("repoll: 30s", "repoll: 0s"))
        fails(base.replace("partnerRatio: 0.1", "partnerRatio: 0.96"))
        fails(base.replace("partnerRatio: 0.1", "partnerRatio: 0.1\n  filterChangeRatio: 1.5"))
        fails(base.replace("partnerRatio: 0.1", "partnerRatio: 0.1\n  scrollDist: zipf"))
        fails(base.replace("callsPerDetail: auto", "callsPerDetail: -1"))
        fails(base.replace("callsPerDetail: auto", "callsPerDetail: many"))
        fails(base.replace("skew: 1.0", "skew: -0.5"))
        fails(base.replace("assert:", "detail: { recheckThreshold: 1.0 }\nassert:"))
        fails(base.replace("assert:", "detail: { waitCap: 50ms }\nassert:"))
        fails(base.replace("assert:", "budget: { detailShare: 0.6, listWaitShare: 0.4 }\nassert:"))
        assertThat(Scenario.parse(base.replace("assert:", "detail: { recheckThreshold: 0.1, waitCap: 1s }\nbudget: { detailShare: 0.1, listWaitShare: 0.05 }\nassert:")).detail?.waitCapMs)
            .isEqualTo(1_000)
    }

    @Test
    fun `audit 표본 비율은 0 초과 1 이하만 받는다`() {
        fails(base.replace("assert:", "audit: { listSampleRate: 0 }\nassert:"))
        fails(base.replace("assert:", "audit: { coverageSampleRate: 1.5 }\nassert:"))
        fails(base.replace("assert:", "audit: { listSampleRate: -0.1 }\nassert:"))
        fails(base.replace("assert:", "audit: { sampleRate: 0.1 }\nassert:"))
        val a = Scenario.parse(base.replace("assert:", "audit: { listSampleRate: 0.06, coverageSampleRate: 1 }\nassert:")).audit
        assertThat(a?.listSampleRate).isEqualTo(0.06)
        assertThat(a?.coverageSampleRate).isEqualTo(1.0)
    }

    @Test
    fun `audit 표본 비율은 환경 변수로 넘기고 없으면 넘기지 않는다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)
        steps(pause, commands).startStack(Scenario.parse(base.replace("assert:", "audit: { listSampleRate: 0.06, coverageSampleRate: 0.03 }\nassert:")))
        steps(pause, commands).startStack(Scenario.parse(base))

        assertThat(commands.ran[0].second).containsEntry("AUDIT_LIST_SAMPLE_RATE", "0.06").containsEntry("AUDIT_COVERAGE_SAMPLE_RATE", "0.03")
        assertThat(commands.ran[1].second.keys).noneMatch { it.startsWith("AUDIT_") }
    }

    @Test
    fun `모르는 2단계 필드는 여전히 오류다`() {
        fails(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  detailRatios: 3"))
        fails(base.replace("assert:", "detail: { waitCapMs: 1000 }\nassert:"))
    }

    @Test
    fun `M37 1단계 설정 파일은 모두 읽히고 k6로 넘기는 1단계 변수는 예전 식과 같다`() {
        val limits = listOf(SupplierLimit(600, 60.0))
        // 2단계 실험 설정(공급사 둘, 상세와 서버 간 조회가 있는 것)은 1단계 식과 다르므로 Stage2ScenarioFilesTest가 따로 본다
        val files = Files.list(Path.of("../scenarios")).use { s -> s.filter { it.toString().endsWith(".yaml") }.toList() }
            .filter { Scenario.parse(Files.readString(it)).let { s -> s.suppliers == listOf("S1") && s.traffic.detailOnly == null && s.traffic.detailRatio == 0.0 } }
        assertThat(files).isNotEmpty()

        files.forEach { file ->
            val s = Scenario.parse(Files.readString(file))
            val env = steps().loadEnv(s, limits, listOf(1.0))

            val t = s.traffic
            val expectedRps = t.listRps ?: (t.demandToBudget!! * 10.0 / (t.scrollMean * s.legacyModel.callsPerListPage * (1 - s.legacyModel.cacheHit) + t.checkoutRatio))
            assertThat(env.getValue("LIST_RPS").toDouble()).describedAs(file.toString()).isEqualTo(expectedRps, Offset.offset(1e-9))
            assertThat(env).describedAs(file.toString()).containsEntry("SHAPE", t.shape).containsEntry("SCROLL_MEAN", t.scrollMean.toString())
                .containsEntry("CHECKOUT_RATIO", t.checkoutRatio.toString()).containsEntry("DURATION", s.duration)
                .containsEntry("STAY_UNIVERSE", t.stayUniverse.toString()).containsEntry("REGIONS", s.data.regions.toString())
            // 2단계 변수는 기본값이라 부하 스크립트는 1단계 흐름으로 돈다
            assertThat(env).containsEntry("DETAIL_RATIO", "0.0").containsEntry("PARTNER_RATIO", "0.0").containsEntry("SCROLL_DIST", "geometric")
            assertThat(env.keys).noneMatch { it.startsWith("DETAIL_ONLY") }
        }
    }

    @Test
    fun `M39 4점2의 바탕 설정에 demandToBudget 1이면 listRps는 손 계산 9점5와 일치한다`() {
        val s = Scenario.parse(base)
        val limits = listOf(SupplierLimit(600, 60.0), SupplierLimit(10, 1.0))

        val env = steps().loadEnv(s, limits, shares = listOf(1.0, 0.35))

        // (3 × 2 + 0.1 × 5 × 1.35 + 3 × 0.1 ÷ 0.9 × 1) × 0.3 + 0.01 = 2.1125, 예산 합 20
        assertThat(env.getValue("LIST_RPS").toDouble()).isEqualTo(20.0 / 2.1125, Offset.offset(1e-9))
        assertThat(env.getValue("LIST_RPS").toDouble()).isBetween(9.4, 9.6)
    }

    @Test
    fun `callsPerDetail이 숫자면 그 값을 쓰고 detailOnly와 새 변수를 k6 변수로 넘긴다`() {
        val yaml = base.replace("callsPerDetail: auto", "callsPerDetail: 2").replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  filterChangeRatio: 0.2\n  scrollDist: fixed\n  detailOnly: { rps: 1, shape: \"burst:100:10:300\", target: hot }")
        val s = Scenario.parse(yaml)

        val env = steps().loadEnv(s, listOf(SupplierLimit(600, 60.0)), shares = listOf(1.0, 0.35))

        assertThat(env).containsEntry("DETAIL_RATIO", "0.1").containsEntry("DWELL_MEAN", "2m").containsEntry("REPOLL", "30s")
            .containsEntry("PARTNER_RATIO", "0.1").containsEntry("FILTER_CHANGE_RATIO", "0.2").containsEntry("SCROLL_DIST", "fixed")
            .containsEntry("DETAIL_ONLY_RPS", "1.0").containsEntry("DETAIL_ONLY_SHAPE", "burst:100:10:300").containsEntry("DETAIL_ONLY_TARGET", "hot")
        assertThat(env).doesNotContainKey("DETAIL_ONLY_USERS")
        assertThat(s.legacy(listOf(1.0, 0.35)).callsPerDetail).isEqualTo(2.0)
        assertThat(Scenario.parse(base).legacy(listOf(1.0, 0.35)).callsPerDetail).isEqualTo(1.35, Offset.offset(1e-9))
    }

    @Test
    fun `traffic subRegionMax가 있으면 SUB_REGION_MAX로 넘기고 없으면 넘기지 않는다`() {
        val limits = listOf(SupplierLimit(600, 60.0))

        val withMax = steps().loadEnv(Scenario.parse(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  subRegionMax: 3")), limits, listOf(1.0))
        val without = steps().loadEnv(Scenario.parse(base), limits, listOf(1.0))

        assertThat(withMax).containsEntry("SUB_REGION_MAX", "3")
        assertThat(without).doesNotContainKey("SUB_REGION_MAX")
    }

    @Test
    fun `traffic subRegionMax가 1보다 작으면 설정 오류다`() {
        assertThatThrownBy { Scenario.parse(base.replace("  partnerRatio: 0.1", "  partnerRatio: 0.1\n  subRegionMax: 0")) }
            .isInstanceOf(ScenarioException::class.java).hasMessageContaining("subRegionMax")
    }

    @Test
    fun `앱 설정은 환경 변수로 넘기고 값이 없는 것은 넘기지 않는다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)
        val withOverrides = base.replace("assert:", "detail: { recheckThreshold: 0.2, waitCap: 2s }\nbudget: { detailShare: 0.2 }\nassert:")

        steps(pause, commands).startStack(Scenario.parse(withOverrides))
        steps(pause, commands).startStack(Scenario.parse(base))

        val (_, first) = commands.ran[0]
        val (_, second) = commands.ran[1]
        assertThat(first).containsEntry("SYNC_POLICY", "harmonic-optimal").containsEntry("PRICES_SKEW", "1.0")
            .containsEntry("DETAIL_RECHECK_THRESHOLD", "0.2").containsEntry("DETAIL_WAIT_CAP_MS", "2000").containsEntry("BUDGET_SHARE_DETAIL", "0.2")
        assertThat(first).doesNotContainKey("BUDGET_SHARE_LIST_WAIT")
        assertThat(second.keys).noneMatch { it.startsWith("DETAIL_") || it.startsWith("BUDGET_") }
    }

    @Test
    fun `부하가 끝난 직후 Redis에서 seen stays와 demand 키를 읽는다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause) { cmd ->
            when {
                cmd.contains("ZRANGE") -> CommandResult(0, "rg000|2027-01-10:2:2-0\nrg001|2027-01-10:2:2-0\n")
                cmd.contains("HGETALL") -> CommandResult(0, "r:rg000\n2|100\np:p000001\n4|100\n")
                else -> CommandResult(0, "")
            }
        }

        val snapshot = steps(pause, commands).readRedisSnapshot().getOrThrow()

        assertThat(snapshot.seenStays).containsExactly("rg000|2027-01-10:2:2-0", "rg001|2027-01-10:2:2-0")
        assertThat(snapshot.demand.keys).containsExactly("2027-01-10:2:2-0")
        assertThat(snapshot.demand.getValue("2027-01-10:2:2-0")).containsEntry("r:rg000", "2|100").containsEntry("p:p000001", "4|100")
        assertThat(commands.ran.last().first).contains("demand:{2027-01-10:2:2-0}")
    }

    @Test
    fun `Redis를 읽지 못하면 수집은 그대로 진행하고 이유를 남긴다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause) { CommandResult(1, "no such service") }

        val collected = steps(pause, commands).collect(Scenario.parse(base), LoadWindow(pause.now, pause.now + 900_000))

        assertThat(collected.redisSnapshot).isNull()
        assertThat(collected.redisSnapshotNote).contains("redis-cli")
        assertThat(pause.sleeps).containsExactly(30_000)
    }

    private class NoMetrics : PrometheusApi {
        override fun query(promql: String, atMs: Long): List<Sample> = emptyList()
    }

    private fun steps(pause: VirtualPause = VirtualPause(), commands: CommandRunner = FakeCommands(pause)) =
        LabSteps(Path.of("."), commands, pause, FakeAdmin(), NoMetrics(), object : AuditSource {
            override fun readAll() = emptyList<String>()
        }, emptyMap(), log = {})
}
