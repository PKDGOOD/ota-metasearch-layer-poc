package io.github.pkdgood.metasearchlayer.lab.run

import java.nio.file.Files
import java.nio.file.Path

/**
 * 실행이 실패하거나 판정이 실패했을 때 컨테이너 진단을 결과 디렉터리의 `diagnostics/`에 남긴다.
 * 서비스마다 `docker inspect`의 `State`(`OOMKilled`, `ExitCode` 포함)를 `<서비스>-state.json`에,
 * app과 mock-supplier는 로그 마지막 500줄을 `<서비스>.log`에 쓴다. 스택을 내리기 전에 부른다.
 * 모으다 실패해도 실행 결과를 바꾸지 않으므로 서비스마다 실패를 `err`로만 알린다.
 */
class Diagnostics(
    private val commands: CommandRunner,
    private val composeFile: String = "deploy/compose.yaml",
    private val services: List<String> = listOf("redis", "kafka", "prometheus", "mock-supplier", "app"),
    private val logServices: Set<String> = setOf("app", "mock-supplier"),
    private val logLines: Int = 500,
) {
    fun collect(resultDir: Path, err: (String) -> Unit) {
        val dir = resultDir.resolve("diagnostics")
        try {
            Files.createDirectories(dir)
        } catch (e: Exception) {
            err("경고: 진단 디렉터리를 만들지 못함: $e")
            return
        }
        for (service in services) {
            try {
                state(service)?.let { Files.writeString(dir.resolve("$service-state.json"), it) }
                if (service in logServices) Files.writeString(dir.resolve("$service.log"), logs(service))
            } catch (e: Exception) {
                err("경고: $service 진단을 남기지 못함: $e")
            }
        }
    }

    private fun compose(vararg args: String) = listOf("docker", "compose", "-f", composeFile) + args

    private fun state(service: String): String? {
        val id = commands.run(compose("ps", "-a", "-q", service)).output.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
            ?: return null
        return commands.run(listOf("docker", "inspect", "--format", "{{json .State}}", id)).output
    }

    private fun logs(service: String): String =
        commands.run(compose("logs", "--no-color", "--tail", logLines.toString(), service)).output
}
