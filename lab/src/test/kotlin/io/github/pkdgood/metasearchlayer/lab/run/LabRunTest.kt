package io.github.pkdgood.metasearchlayer.lab.run

import io.github.pkdgood.metasearchlayer.lab.audit.FakeGroundTruth
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class LabRunTest {
    @TempDir
    lateinit var tmp: Path

    private val relaxed = Files.readString(Path.of("../scenarios/relaxed.yaml"))

    private class Metrics(private val browse: Double) : PrometheusApi {
        override fun query(promql: String, atMs: Long): List<Sample> = when {
            promql.contains("gateway_calls_on_browse") -> listOf(Sample(emptyMap(), browse))
            promql.contains("window_requests_max") -> listOf(Sample(mapOf("sid" to "S1"), 500.0))
            promql.contains("rate_limited") -> emptyList()
            promql.contains("store_memory_bytes") -> listOf(Sample(emptyMap(), 1.0e8))
            else -> emptyList()
        }
    }

    private class Audit(private val lines: List<String>) : AuditSource {
        override fun readAll() = lines
    }

    private fun repo(): Path {
        Files.createDirectories(tmp.resolve("deploy/suppliers"))
        Files.copy(Path.of("../deploy/suppliers/S1.yaml"), tmp.resolve("deploy/suppliers/S1.yaml"))
        return tmp
    }

    private fun run(yaml: String, browse: Double = 0.0, pause: VirtualPause = VirtualPause(), keep: Boolean = false): Triple<Int, FakeCommands, Path> {
        val root = repo()
        val file = root.resolve("scenario.yaml").also { Files.writeString(it, yaml) }
        val commands = FakeCommands(pause, processMs = 5_000)
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(browse), Audit(emptyList()), emptyMap())
        val lab = LabRun(root, steps, FakeGroundTruth(), pause, commands)
        val errors = mutableListOf<String>()
        val code = lab.run(file, keep) { errors += it }
        return Triple(code, commands, root.resolve("results"))
    }

    // 표본이 없는 실행이므로 Q1은 판단하지 못한다. 이 시나리오는 Q1을 빼서 통과를 확인한다.
    private val passing = "assert: [I1, I2, I4, Q2, Q3]"

    @Test
    fun `M7 설정에 모르는 필드가 있으면 종료 코드 2로 끝나고 compose는 건드리지 않는다`() {
        val (code, commands, _) = run(relaxed.replace("warmStays: 20", "warmStays: 20\nwhat: 1"))

        assertThat(code).isEqualTo(2)
        assertThat(commands.ran).isEmpty()
    }

    @Test
    fun `판정이 모두 통과하면 0으로 끝나고 결과 파일을 남기고 compose를 내린다`() {
        val (code, commands, results) = run(relaxed.replace("assert: [I1, I2, I4, Q1, Q2, Q3]", passing).replace("warmup: 2m", "warmup: 1s"))

        assertThat(code).isEqualTo(0)
        val dir = Files.list(results).use { it.toList() }.single()
        assertThat(dir.fileName.toString()).startsWith("relaxed-")
        assertThat(Files.list(dir).use { s -> s.map { it.fileName.toString() }.toList() })
            .containsExactlyInAnyOrder("scenario.yaml", "summary.json", "audit-events.jsonl", "metrics.json", "environment.json", "redis-snapshot.json")
        assertThat(Files.readString(dir.resolve("summary.json"))).contains("\"pass\" : true").contains("\"I1\"")
        assertThat(Files.readString(dir.resolve("scenario.yaml"))).isEqualTo(relaxed.replace("assert: [I1, I2, I4, Q1, Q2, Q3]", passing).replace("warmup: 2m", "warmup: 1s"))
        assertThat(commands.ran.last().first).contains("down")
    }

    @Test
    fun `판정이 하나라도 실패하면 1로 끝난다`() {
        val (code, _, _) = run(relaxed.replace("assert: [I1, I2, I4, Q1, Q2, Q3]", passing).replace("warmup: 2m", "warmup: 1s"), browse = 2.0)

        assertThat(code).isEqualTo(1)
    }

    @Test
    fun `표본이 모자라 판단하지 못한 항목이 있어도 1로 끝난다`() {
        val (code, _, _) = run(relaxed.replace("warmup: 2m", "warmup: 1s"))

        assertThat(code).isEqualTo(1)
    }

    @Test
    fun `keep이면 compose를 내리지 않는다`() {
        val (_, commands, _) = run(relaxed.replace("warmup: 2m", "warmup: 1s"), keep = true)

        assertThat(commands.ran.none { it.first.contains("down") }).isTrue()
    }

    @Test
    fun `실행 중 실패하면 2로 끝나고 compose는 내린다`() {
        val pause = VirtualPause()
        val root = repo()
        val file = root.resolve("s.yaml").also { Files.writeString(it, relaxed) }
        val commands = FakeCommands(pause, answer = { if (it.contains("up")) CommandResult(1, "no docker") else CommandResult(0, "") })
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(0.0), Audit(emptyList()), emptyMap())

        val code = LabRun(root, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { }

        assertThat(code).isEqualTo(2)
        assertThat(commands.ran.last().first).contains("down")
    }

    @Test
    fun `compose down이 실패하면 판정은 summary에 남기고 종료 코드는 2다`() {
        val pause = VirtualPause()
        val root = repo()
        val yaml = relaxed.replace("assert: [I1, I2, I4, Q1, Q2, Q3]", passing).replace("warmup: 2m", "warmup: 1s")
        val file = root.resolve("s.yaml").also { Files.writeString(it, yaml) }
        val commands = FakeCommands(pause, processMs = 5_000, answer = { if (it.contains("down")) CommandResult(1, "busy") else CommandResult(0, "") })
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(0.0), Audit(emptyList()), emptyMap())
        val errors = mutableListOf<String>()

        val code = LabRun(root, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { errors += it }

        assertThat(code).isEqualTo(2)
        assertThat(errors.single()).contains("경고")
        val dir = Files.list(root.resolve("results")).use { it.toList() }.single()
        assertThat(Files.readString(dir.resolve("summary.json"))).contains("\"pass\" : true")
    }

    @Test
    fun `compose가 실패하면 실패한 단계와 전체 스택을 stderr와 error txt에 남긴다`() {
        val pause = VirtualPause()
        val root = repo()
        val file = root.resolve("s.yaml").also { Files.writeString(it, relaxed) }
        val commands = FakeCommands(pause, answer = { if (it.contains("up")) CommandResult(1, "no docker") else CommandResult(0, "") })
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(0.0), Audit(emptyList()), emptyMap())
        val errors = mutableListOf<String>()

        val code = LabRun(root, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { errors += it }

        assertThat(code).isEqualTo(2)
        val dir = Files.list(root.resolve("results")).use { it.toList() }.single()
        val errorFile = Files.readString(dir.resolve("error.txt"))
        assertThat(errorFile).contains("2단계").contains("LabRunException").contains("at ").contains("startStack")
        assertThat(errors.single()).contains("2단계").contains("startStack")
        assertThat(Files.exists(dir.resolve("summary.json"))).isFalse()
    }

    private fun diagnosticAnswer(command: List<String>): CommandResult = when {
        command.contains("up") -> CommandResult(1, "no docker")
        command.contains("ps") -> CommandResult(0, "id-${command.last()}\n")
        command.contains("inspect") -> CommandResult(0, "{\"OOMKilled\":true,\"ExitCode\":137}")
        command.contains("logs") -> CommandResult(0, "log of ${command.last()}")
        else -> CommandResult(0, "")
    }

    @Test
    fun `실행이 실패하면 스택을 내리기 전에 서비스별 상태와 app과 mock-supplier 로그를 남긴다`() {
        val pause = VirtualPause()
        val root = repo()
        val file = root.resolve("s.yaml").also { Files.writeString(it, relaxed) }
        val commands = FakeCommands(pause, answer = ::diagnosticAnswer)
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(0.0), Audit(emptyList()), emptyMap())

        LabRun(root, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { }

        val dir = Files.list(root.resolve("results")).use { it.toList() }.single().resolve("diagnostics")
        assertThat(Files.readString(dir.resolve("app-state.json"))).contains("OOMKilled").contains("137")
        assertThat(Files.exists(dir.resolve("redis-state.json"))).isTrue()
        assertThat(Files.readString(dir.resolve("app.log"))).isEqualTo("log of app")
        assertThat(Files.exists(dir.resolve("mock-supplier.log"))).isTrue()
        assertThat(Files.exists(dir.resolve("redis.log"))).isFalse()
        val logsCommand = commands.ran.map { it.first }.first { it.contains("logs") && it.last() == "app" }
        assertThat(logsCommand).containsSequence("--tail", "500")
        val collectedAt = commands.ran.indexOfFirst { it.first.contains("inspect") }
        assertThat(collectedAt).isLessThan(commands.ran.indexOfFirst { it.first.contains("down") })
    }

    @Test
    fun `판정이 실패해도 진단을 남긴다`() {
        val (code, commands, _) = run(relaxed.replace("warmup: 2m", "warmup: 1s"))

        assertThat(code).isEqualTo(1)
        assertThat(commands.ran.any { it.first.contains("logs") }).isTrue()
    }

    @Test
    fun `판정이 모두 통과하면 진단을 남기지 않는다`() {
        val (code, commands, _) = run(relaxed.replace("assert: [I1, I2, I4, Q1, Q2, Q3]", passing).replace("warmup: 2m", "warmup: 1s"))

        assertThat(code).isEqualTo(0)
        assertThat(commands.ran.none { it.first.contains("logs") }).isTrue()
    }

    @Test
    fun `진단을 모으는 명령이 던져도 실행 결과는 그대로다`() {
        val pause = VirtualPause()
        val root = repo()
        val file = root.resolve("s.yaml").also { Files.writeString(it, relaxed) }
        val commands = FakeCommands(pause, answer = { if (it.contains("ps")) throw IllegalStateException("boom") else diagnosticAnswer(it) })
        val steps = LabSteps(root, commands, pause, FakeAdmin(), Metrics(0.0), Audit(emptyList()), emptyMap())

        val code = LabRun(root, steps, FakeGroundTruth(), pause, commands).run(file, keep = false) { }

        assertThat(code).isEqualTo(2)
        assertThat(commands.ran.last().first).contains("down")
    }

    @Test
    fun `설정 오류는 결과 디렉터리가 없으므로 error txt를 쓰지 않는다`() {
        val (_, _, results) = run(relaxed.replace("warmStays: 20", "warmStays: 20\nwhat: 1"))

        assertThat(Files.exists(results)).isFalse()
    }

    @Test
    fun `인자가 틀리면 사용법을 보이고 2로 끝난다`() {
        assertThat(io.github.pkdgood.metasearchlayer.lab.execute(emptyList())).isEqualTo(2)
        assertThat(io.github.pkdgood.metasearchlayer.lab.execute(listOf("sweep", "x"))).isEqualTo(2)
    }
}
