package io.github.pkdgood.metasearchlayer.lab

import io.github.pkdgood.metasearchlayer.core.policy.SyncPolicies
import io.github.pkdgood.metasearchlayer.lab.audit.HttpGroundTruth
import io.github.pkdgood.metasearchlayer.lab.audit.PolicyLookup
import io.github.pkdgood.metasearchlayer.lab.run.Endpoints
import io.github.pkdgood.metasearchlayer.lab.run.ExitCodes
import io.github.pkdgood.metasearchlayer.lab.run.HttpAdminApi
import io.github.pkdgood.metasearchlayer.lab.run.HttpPrometheus
import io.github.pkdgood.metasearchlayer.lab.run.KafkaAuditSource
import io.github.pkdgood.metasearchlayer.lab.run.LabRun
import io.github.pkdgood.metasearchlayer.lab.run.LabRunScenarioRunner
import io.github.pkdgood.metasearchlayer.lab.run.LabSteps
import io.github.pkdgood.metasearchlayer.lab.run.Sweep
import io.github.pkdgood.metasearchlayer.lab.run.SweepPlot
import io.github.pkdgood.metasearchlayer.lab.run.SystemCommandRunner
import io.github.pkdgood.metasearchlayer.lab.run.SystemPause
import io.github.pkdgood.metasearchlayer.lab.run.httpHealthy
import java.nio.file.Path
import kotlin.system.exitProcess

private const val USAGE = """사용법:
  lab run <설정 파일> [--keep]
  lab sweep <설정 파일> --param <점으로 이은 키> --values v1,v2,...
  lab plot <sweep.csv>"""

fun main(args: Array<String>) {
    exitProcess(execute(args.toList()))
}

internal fun execute(args: List<String>): Int {
    val repoRoot = Path.of("").toAbsolutePath()
    return when {
        args.firstOrNull() == "run" && args.size >= 2 && args.drop(2).all { it == "--keep" } ->
            buildLabRun(repoRoot).run(repoRoot.resolve(args[1]), keep = args.contains("--keep"))
        args.firstOrNull() == "sweep" && args.size == 6 && args[2] == "--param" && args[4] == "--values" ->
            Sweep(repoRoot, LabRunScenarioRunner(buildLabRun(repoRoot)), SystemPause)
                .run(repoRoot.resolve(args[1]), args[3], args[5].split(','))
        args.firstOrNull() == "plot" && args.size == 2 -> try {
            val csv = repoRoot.resolve(args[1])
            println("그렸다: ${SweepPlot.plot(csv)}")
            SweepPlot.plotSelection(csv)?.let { println("그렸다: $it") }
            ExitCodes.PASS
        } catch (e: Exception) {
            System.err.println("그래프를 그리지 못함: $e")
            ExitCodes.ERROR
        }
        else -> {
            System.err.println(USAGE)
            ExitCodes.ERROR
        }
    }
}

/** 이론 한계(08 문서 6.1)가 쓰는 정책 구현. 앱이 쓰는 `core.policy`의 것을 이름으로 찾는다. */
internal val corePolicies = PolicyLookup(SyncPolicies::byName)

private fun buildLabRun(repoRoot: Path): LabRun {
    val endpoints = Endpoints()
    val commands = SystemCommandRunner(repoRoot)
    val steps = LabSteps(
        repoRoot = repoRoot,
        commands = commands,
        pause = SystemPause,
        admin = HttpAdminApi(endpoints.mock),
        prometheus = HttpPrometheus(endpoints.prometheus),
        auditSource = KafkaAuditSource(endpoints.kafka, "audit-events"),
        healthChecks = mapOf(
            "app" to { httpHealthy("${endpoints.app}/actuator/health") },
            "mock-supplier" to { httpHealthy("${endpoints.mock}/actuator/health") },
            "prometheus" to { httpHealthy("${endpoints.prometheus}/-/ready") },
            "redis" to {
                commands.run(listOf("docker", "compose", "-f", "deploy/compose.yaml", "exec", "-T", "redis", "redis-cli", "ping")).output.trim() == "PONG"
            },
        ),
        endpoints = endpoints,
    )
    return LabRun(repoRoot, steps, HttpGroundTruth(endpoints.mock), SystemPause, commands, policies = corePolicies)
}
