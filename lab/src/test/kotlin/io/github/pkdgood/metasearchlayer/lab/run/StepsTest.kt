package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.SupplierLimit
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class StepsTest {
    private val yaml = Files.readString(Path.of("../scenarios/relaxed.yaml"))
    private val scenario = Scenario.parse(yaml)
    private val limits = listOf(SupplierLimit(600, 60.0))

    private class NoMetrics : PrometheusApi {
        override fun query(promql: String, atMs: Long): List<Sample> = emptyList()
    }

    private class FixedAudit(private val lines: List<String>) : AuditSource {
        override fun readAll() = lines
    }

    private fun steps(
        pause: VirtualPause,
        commands: CommandRunner,
        admin: AdminApi = FakeAdmin(),
        audit: AuditSource = FixedAudit(emptyList()),
        health: Map<String, () -> Boolean> = emptyMap(),
        log: (String) -> Unit = {},
    ) = LabSteps(Path.of("."), commands, pause, admin, NoMetrics(), audit, health, log = log)

    @Test
    fun `2단계는 compose로 다섯 서비스를 띄우고 시드와 규모를 환경 변수로 넘긴다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)

        steps(pause, commands).startStack(scenario)

        val (cmd, env) = commands.ran.single()
        assertThat(cmd).containsSequence("docker", "compose", "-f", "deploy/compose.yaml", "up", "-d")
        assertThat(cmd).contains("redis", "kafka", "prometheus", "mock-supplier", "app")
        assertThat(env).containsEntry("SEED", "20261129").containsEntry("DATA_PROPERTIES", "20000").containsEntry("SUPPLIERS", "S1")
    }

    @Test
    fun `2단계는 이미지를 지금 코드로 다시 빌드해서 띄운다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)

        steps(pause, commands).startStack(scenario)

        val (cmd, _) = commands.ran.single()
        assertThat(cmd).containsSequence("up", "-d", "--build")
    }

    @Test
    fun `compose가 실패하면 실행 실패다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause, answer = { CommandResult(1, "boom") })

        assertThatThrownBy { steps(pause, commands).startStack(scenario) }.isInstanceOf(LabRunException::class.java).hasMessageContaining("boom")
    }

    @Test
    fun `3단계는 모두 건강해질 때까지 기다리고 시간이 지나면 어느 것이 안 건강한지 알린다`() {
        val pause = VirtualPause()
        var polls = 0
        val health = mapOf("app" to { ++polls >= 3 }, "redis" to { true })
        steps(pause, FakeCommands(pause), health = health).awaitHealthy(timeoutMs = 60_000, pollMs = 1_000)

        assertThat(polls).isEqualTo(3)
        assertThat(pause.sleeps).hasSize(2)

        val never = mapOf("app" to { false }, "redis" to { true })
        assertThatThrownBy { steps(VirtualPause(), FakeCommands(pause), health = never).awaitHealthy(timeoutMs = 5_000, pollMs = 1_000) }
            .isInstanceOf(LabRunException::class.java).hasMessageContaining("app")
    }

    @Test
    fun `4단계는 reset 뒤에 supplierOverrides를 공급사마다 건다`() {
        val pause = VirtualPause()
        val admin = FakeAdmin()

        steps(pause, FakeCommands(pause), admin).resetAndOverride(scenario)

        assertThat(admin.calls).containsExactly("reset", "chaos S1 {latencyMultiplier=1.0, changeRateMultiplier=1.0}")
    }

    @Test
    fun `5단계는 warmStays만큼을 seen stays에 넣고 warmup 동안 기다린다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)

        steps(pause, commands).warm(scenario)

        val cmd = commands.ran.single().first
        assertThat(cmd).containsSequence("exec", "-T", "redis", "redis-cli", "ZADD", "seen:stays")
        val members = cmd.drop(cmd.indexOf("seen:stays") + 1).chunked(2).map { it[1] }
        assertThat(members).hasSize(20).doesNotHaveDuplicates()
        assertThat(members.first()).matches("rg\\d{3}\\|\\d{4}-\\d{2}-\\d{2}:[1-3]:\\d-\\d")
        assertThat(pause.sleeps.last()).isEqualTo(120_000)
    }

    @Test
    fun `6단계는 k6에 설정을 환경 변수로 넘기고 faults를 정해진 시각에 건다`() {
        val pause = VirtualPause()
        val admin = FakeAdmin().also { it.clock = { pause.now } }
        val commands = FakeCommands(pause, processMs = 10_000)
        val withFaults = scenario.copy(
            duration = "10s",
            faults = listOf(
                FaultSpec("6s", "S1", mapOf("outage" to false)),
                FaultSpec("3s", "S1", mapOf("outage" to true)),
            ),
        )
        val start = pause.now

        val window = steps(pause, commands, admin).runLoad(withFaults, limits, Path.of("/tmp/results"))

        val cmd = commands.started.single()
        assertThat(cmd.take(2)).containsExactly("k6", "run")
        assertThat(cmd).containsSequence("--summary-export", "/tmp/results/k6-summary.json")
        assertThat(cmd).contains("BASE_URL=http://localhost:8080", "SHAPE=constant", "DURATION=10s", "REGIONS=40")
        assertThat(cmd.last()).isEqualTo("load/browse.js")
        assertThat(admin.times.map { it.second }).containsExactly("chaos S1 {outage=true}", "chaos S1 {outage=false}")
        assertThat(admin.times[0].first - start).isBetween(3_000, 4_000)
        assertThat(admin.times[1].first - start).isBetween(6_000, 7_000)
        assertThat(window.endMs - window.startMs).isBetween(10_000, 11_000)
    }

    @Test
    fun `demandToBudget면 계산선의 식으로 listRps를 구해 LIST_RPS로 넘긴다`() {
        val pause = VirtualPause()

        val env = steps(pause, FakeCommands(pause)).loadEnv(scenario, limits)

        // 예산 10/초의 절반 = 5, 리스트 1건(첫 페이지)당 3 × 2 × 0.3 + 0.01 = 1.81호출
        assertThat(env.getValue("LIST_RPS").toDouble()).isEqualTo(5.0 / 1.81, org.assertj.core.data.Offset.offset(1e-9))
    }

    @Test
    fun `k6가 비정상 종료하면 실행 실패다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause, processMs = 1_000, processExit = 99)

        assertThatThrownBy { steps(pause, commands).runLoad(scenario, limits, Path.of("/tmp/r")) }.isInstanceOf(LabRunException::class.java)
    }

    @Test
    fun `7단계는 30초 기다린 뒤 지표와 대조용 기록을 모은다`() {
        val pause = VirtualPause()
        val steps = steps(pause, FakeCommands(pause), audit = FixedAudit(listOf("""{"atMs":1800000001000}""", """{"atMs":1800000002000}""")))

        val collected = steps.collect(scenario, LoadWindow(pause.now, pause.now + 600_000))

        assertThat(pause.sleeps).containsExactly(30_000)
        assertThat(collected.auditLines).hasSize(2)
        assertThat(collected.metrics.gatewayCallsOnBrowse).isEqualTo(0.0)
    }

    @Test
    fun `중단 구간은 outage를 켠 시각부터 끈 시각까지다`() {
        val pause = VirtualPause()
        val s = scenario.copy(
            faults = listOf(FaultSpec("4m", "S1", mapOf("outage" to true)), FaultSpec("6m", "S1", mapOf("outage" to false))),
        )

        val ranges = steps(pause, FakeCommands(pause)).outageRanges(s, LoadWindow(1_000_000, 1_600_000))

        assertThat(ranges).containsExactly(1_240_000L..1_360_000L)
        assertThat(steps(pause, FakeCommands(pause)).outageRanges(scenario, LoadWindow(0, 1))).isEmpty()
    }

    @Test
    fun `9단계는 compose down을 부른다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause)

        steps(pause, commands).teardown()

        assertThat(commands.ran.single().first).containsSequence("down", "-v")
    }

    @Test
    fun `중단이 여럿이면 구간을 모두 돌려주고 끄지 않은 중단은 부하 끝까지다`() {
        val pause = VirtualPause()
        val s = scenario.copy(
            faults = listOf(
                FaultSpec("1m", "S1", mapOf("outage" to true)), FaultSpec("2m", "S1", mapOf("outage" to false)),
                FaultSpec("5m", "S1", mapOf("outage" to true)),
            ),
        )

        val ranges = steps(pause, FakeCommands(pause)).outageRanges(s, LoadWindow(0, 600_000))

        assertThat(ranges).containsExactly(60_000L..120_000L, 300_000L..600_000L)
    }

    @Test
    fun `장애 주입이 실패하면 k6를 종료하고 예외를 넘긴다`() {
        val pause = VirtualPause()
        val admin = FakeAdmin().also { it.failOn = { c -> c.contains("outage=true") } }
        val commands = FakeCommands(pause, processMs = 60_000)
        val s = scenario.copy(duration = "1m", faults = listOf(FaultSpec("2s", "S1", mapOf("outage" to true))))

        assertThatThrownBy { steps(pause, commands, admin).runLoad(s, limits, Path.of("/tmp/r")) }.isInstanceOf(LabRunException::class.java)

        assertThat(commands.destroyed).isEqualTo(1)
    }

    @Test
    fun `7단계는 이번 실행 구간의 대조용 기록만 남긴다`() {
        val pause = VirtualPause(now = 1_000_000)
        val lines = listOf(
            """{"type":"QUOTE","atMs":999000}""", """{"type":"QUOTE","atMs":1000500}""", """{"type":"QUOTE","atMs":1030001}""",
        )
        val steps = steps(pause, FakeCommands(pause), audit = FixedAudit(lines))

        val collected = steps.collect(scenario, LoadWindow(1_000_000, 1_000_000), settleMs = 30_000)

        assertThat(collected.auditLines).containsExactly(lines[1])
    }

    @Test
    fun `장애는 폴링 없이 다음 장애 시각까지 기다렸다 적용하고 k6가 먼저 끝나면 남은 장애는 적용하지 않고 로그를 남긴다`() {
        val pause = VirtualPause()
        val admin = FakeAdmin().also { it.clock = { pause.now } }
        val commands = FakeCommands(pause, processMs = 5_000)
        val logs = mutableListOf<String>()
        val s = scenario.copy(
            duration = "10s",
            faults = listOf(FaultSpec("2s", "S1", mapOf("outage" to true)), FaultSpec("8s", "S1", mapOf("outage" to false))),
        )
        val start = pause.now

        val window = steps(pause, commands, admin, log = { logs += it }).runLoad(s, limits, Path.of("/tmp/r"))

        assertThat(admin.times.map { it.first - start }).containsExactly(2_000L)
        assertThat(pause.sleeps).isEmpty()
        assertThat(window.endMs - window.startMs).isEqualTo(5_000)
        assertThat(logs.single()).contains("outage=false")
    }

    @Test
    fun `9단계는 compose down이 실패하면 예외를 던진다`() {
        val pause = VirtualPause()
        val commands = FakeCommands(pause, answer = { CommandResult(1, "busy") })

        assertThatThrownBy { steps(pause, commands).teardown() }.isInstanceOf(LabRunException::class.java).hasMessageContaining("busy")
    }
}
