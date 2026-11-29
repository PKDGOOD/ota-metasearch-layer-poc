package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.AuditLog
import io.github.pkdgood.metasearchlayer.lab.audit.CollectedMetrics
import io.github.pkdgood.metasearchlayer.lab.audit.FakeGroundTruth
import io.github.pkdgood.metasearchlayer.lab.audit.Judge
import io.github.pkdgood.metasearchlayer.lab.audit.JudgeConfig
import io.github.pkdgood.metasearchlayer.lab.audit.LegacyModel
import io.github.pkdgood.metasearchlayer.lab.audit.Summary
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** 앱 여러 대(작업 3-1): `replicas` 설정, 기동 명령, 건강 확인, 인스턴스별 지표의 집계(08 문서 4.4, 5절, 6.6) */
class ReplicasTest {
    @TempDir
    lateinit var tmp: Path

    private val relaxed = Files.readString(Path.of("../scenarios/relaxed.yaml"))

    private fun scenario(replicas: String? = null) = Scenario.parse(relaxed + (replicas?.let { "\nreplicas: $it\n" } ?: ""))

    private class Fake(private val answer: (String) -> List<Sample>) : PrometheusApi {
        val asked = mutableListOf<String>()

        override fun query(promql: String, atMs: Long): List<Sample> {
            asked += promql
            return answer(promql)
        }
    }

    private fun steps(pause: VirtualPause, commands: CommandRunner, prometheus: PrometheusApi = Fake { emptyList() }) =
        LabSteps(Path.of("."), commands, pause, FakeAdmin(), prometheus, object : AuditSource {
            override fun readAll() = emptyList<String>()
        }, emptyMap(), log = {})

    @Test
    fun `RP5 replicas가 없으면 1이고 3은 3이며 0과 소수는 설정 오류다`() {
        assertThat(scenario().replicaCount).isEqualTo(1)
        assertThat(scenario("3").replicaCount).isEqualTo(3)
        assertThatThrownBy { scenario("0") }.isInstanceOf(ScenarioException::class.java).hasMessageContaining("replicas")
        assertThatThrownBy { scenario("1.5") }.isInstanceOf(ScenarioException::class.java).hasMessageContaining("replicas")
        assertThatThrownBy { scenario("-2") }.isInstanceOf(ScenarioException::class.java)
    }

    @Test
    fun `RP5 replicas가 틀린 실행은 compose를 건드리지 않고 종료 코드 2로 끝난다`() {
        Files.createDirectories(tmp.resolve("deploy/suppliers"))
        Files.copy(Path.of("../deploy/suppliers/S1.yaml"), tmp.resolve("deploy/suppliers/S1.yaml"))
        val file = tmp.resolve("s.yaml").also { Files.writeString(it, relaxed + "\nreplicas: 0\n") }
        val pause = VirtualPause()
        val commands = FakeCommands(pause)
        val lab = LabRun(tmp, steps(pause, commands), FakeGroundTruth(), pause, commands)

        assertThat(lab.run(file, keep = false) { }).isEqualTo(2)
        assertThat(commands.ran).isEmpty()
    }

    @Test
    fun `lab sweep의 param replicas로 값마다 replicas를 바꿔 설정 사본을 만든다`() {
        val seen = mutableListOf<Int>()
        val runner = ScenarioRunner { file ->
            seen += Scenario.parse(Files.readString(file)).replicaCount
            RunOutcome(0, null)
        }
        val base = tmp.resolve("l1.yaml").also { Files.copy(Path.of("../scenarios/l1-replicas.yaml"), it) }

        val code = Sweep(tmp, runner, VirtualPause()).run(base, "replicas", listOf("1", "3"), err = {})

        assertThat(code).isEqualTo(0)
        assertThat(seen).containsExactly(1, 3)
    }

    @Test
    fun `RP6 replicas 3이면 scale과 app-lb와 앱 힙 옵션을 넘기고 1이면 힙 옵션을 넘기지 않는다`() {
        val pause = VirtualPause()
        val three = FakeCommands(pause)
        steps(pause, three).startStack(scenario("3"))
        val (cmd3, env3) = three.ran.single()

        assertThat(cmd3).containsSequence("up", "-d", "--build", "--scale", "app=3")
        assertThat(cmd3).contains("app", "app-lb")
        assertThat(env3).containsEntry("APP_JAVA_OPTS", "-Xmx1g")

        val one = FakeCommands(pause)
        steps(pause, one).startStack(scenario())
        val (cmd1, env1) = one.ran.single()

        assertThat(cmd1).containsSequence("--scale", "app=1")
        assertThat(cmd1).contains("app-lb")
        assertThat(env1).doesNotContainKey("APP_JAVA_OPTS")
    }

    @Test
    fun `RP7 앱이 둘만 떠 있고 replicas가 3이면 셋이 될 때까지 기다리고 시한이 지나면 실패한다`() {
        val pause = VirtualPause()
        var polls = 0
        val growing = Fake { listOf(Sample(emptyMap(), if (++polls < 3) 2.0 else 3.0)) }
        steps(pause, FakeCommands(pause), growing).awaitHealthy(timeoutMs = 60_000, pollMs = 1_000, replicas = 3)

        assertThat(polls).isEqualTo(3)
        assertThat(growing.asked).allMatch { it == "count(up{job=\"app\"} == 1)" }

        val stuck = Fake { listOf(Sample(emptyMap(), 2.0)) }
        assertThatThrownBy { steps(VirtualPause(), FakeCommands(pause), stuck).awaitHealthy(timeoutMs = 5_000, pollMs = 1_000, replicas = 3) }
            .isInstanceOf(LabRunException::class.java).hasMessageContaining("app-replicas(3)")
    }

    @Test
    fun `RP7 replicas가 1이면 Prometheus의 up을 묻지 않는다`() {
        val pause = VirtualPause()
        val api = Fake { emptyList() }

        steps(pause, FakeCommands(pause), api).awaitHealthy(timeoutMs = 5_000, pollMs = 1_000, replicas = 1)

        assertThat(api.asked).isEmpty()
    }

    @Test
    fun `RP8 인스턴스마다 시리즈가 나뉜 저장소 메모리는 집계해서 읽고 가장 큰 값을 쓴다`() {
        val api = Fake { q ->
            if (q.contains("store_memory_bytes")) listOf(Sample(mapOf("instance" to "a"), 100e6), Sample(mapOf("instance" to "b"), 120e6)) else emptyList()
        }

        val m = MetricsCollector(api).collect(0, 600_000, emptyList())

        assertThat(m.storeMemoryMaxBytes).isEqualTo(120e6)
        assertThat(api.asked).anyMatch { it.startsWith("max(max_over_time(metasearchlayer_store_memory_bytes") }
    }

    @Test
    fun `인스턴스별 시리즈는 공급사와 인스턴스로 묶어 읽고 담당 게이지는 최댓값과 마지막 값을 읽는다`() {
        val api = Fake { q ->
            when {
                q == "count(up{job=\"app\"} == 1)" -> listOf(Sample(emptyMap(), 3.0))
                q.startsWith("sum by (sid, instance) (increase(metasearchlayer_budget_granted_total") ->
                    listOf(Sample(mapOf("sid" to "S1", "instance" to "a:8080"), 300.0), Sample(mapOf("sid" to "S1", "instance" to "b:8080"), 280.0))
                q.startsWith("max_over_time((sum by (sid) (metasearchlayer_sync_scorer_held))[600s:5s]") -> listOf(Sample(mapOf("sid" to "S1"), 1.0))
                q == "sum by (sid) (metasearchlayer_sync_scorer_held)" -> listOf(Sample(mapOf("sid" to "S1"), 1.0))
                else -> emptyList()
            }
        }

        val m = MetricsCollector(api).collect(0, 600_000, emptyList()).stage3

        assertThat(m.replicasObserved).isEqualTo(3.0)
        assertThat(m.grantedByInstance).isEqualTo(mapOf("S1" to mapOf("a:8080" to 300.0, "b:8080" to 280.0)))
        assertThat(m.scorerHolders.getValue("S1").max).isEqualTo(1.0)
        assertThat(m.scorerHolders.getValue("S1").atEnd).isEqualTo(1.0)
    }

    @Test
    fun `담당 게이지나 up 시리즈가 없는 예전 실행의 지표는 비어 있다`() {
        val m = MetricsCollector(Fake { emptyList() }).collect(0, 600_000, emptyList()).stage3

        assertThat(m.replicasObserved).isNull()
        assertThat(m.grantedByInstance).isEmpty()
        assertThat(m.scorerHolders).isEmpty()
    }

    @Test
    fun `environment json에 replicas와 앱 힙 옵션을 적는다`() {
        Files.createDirectories(tmp.resolve("deploy/suppliers"))
        Files.copy(Path.of("../deploy/suppliers/S1.yaml"), tmp.resolve("deploy/suppliers/S1.yaml"))
        val pause = VirtualPause()
        val commands = FakeCommands(pause, processMs = 5_000)
        val lab = LabRun(tmp, steps(pause, commands), FakeGroundTruth(), pause, commands)
        val s = scenario("3")
        val dir = Files.createDirectories(tmp.resolve("out"))

        lab.write(dir, s, relaxed, Summary("n", 0, 1.0, 1, emptyMeasured(), emptyMap(), true),
            Collected(CollectedMetrics(0.0, emptyMap(), emptyMap(), 0.0, emptyMap(), 0.0, 0.0, emptyMap(), null, null), emptyList()))

        val env = Files.readString(dir.resolve("environment.json"))
        assertThat(env).contains("\"replicas\" : 3").contains("\"APP_JAVA_OPTS\" : \"-Xmx1g\"")
    }

    private fun emptyMeasured() = Judge.judge(
        JudgeConfig(
            "n", 1, 0, 1.0, emptyList(), emptyMap(), emptyMap(), LegacyModel(1.0, 0.0), 1, 1.0, 1.0, 0,
        ),
        AuditLog(),
        CollectedMetrics(0.0, emptyMap(), emptyMap(), 0.0, emptyMap(), 0.0, 0.0, emptyMap(), null, null),
        FakeGroundTruth(),
    ).measures
}
