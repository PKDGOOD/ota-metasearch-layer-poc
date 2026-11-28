package io.github.pkdgood.metasearchlayer.lab

import io.github.pkdgood.metasearchlayer.lab.audit.HttpGroundTruth
import io.github.pkdgood.metasearchlayer.lab.run.Endpoints
import io.github.pkdgood.metasearchlayer.lab.run.ExitCodes
import io.github.pkdgood.metasearchlayer.lab.run.HttpAdminApi
import io.github.pkdgood.metasearchlayer.lab.run.HttpPrometheus
import io.github.pkdgood.metasearchlayer.lab.run.KafkaAuditSource
import io.github.pkdgood.metasearchlayer.lab.run.LabRun
import io.github.pkdgood.metasearchlayer.lab.run.LabSteps
import io.github.pkdgood.metasearchlayer.lab.run.SystemCommandRunner
import io.github.pkdgood.metasearchlayer.lab.run.SystemPause
import io.github.pkdgood.metasearchlayer.lab.run.httpHealthy
import java.nio.file.Path
import kotlin.system.exitProcess

private const val USAGE = "사용법: lab run <설정 파일> [--keep]"

fun main(args: Array<String>) {
    exitProcess(execute(args.toList()))
}

internal fun execute(args: List<String>): Int {
    if (args.firstOrNull() != "run" || args.size < 2 || args.drop(2).any { it != "--keep" }) {
        System.err.println(USAGE)
        return ExitCodes.ERROR
    }
    val repoRoot = Path.of("").toAbsolutePath()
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
    val run = LabRun(repoRoot, steps, HttpGroundTruth(endpoints.mock), SystemPause, commands)
    return run.run(repoRoot.resolve(args[1]), keep = args.contains("--keep"))
}
