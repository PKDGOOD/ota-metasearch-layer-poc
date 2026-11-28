package io.github.pkdgood.metasearchlayer.lab.run

import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.serialization.StringDeserializer
import tools.jackson.databind.json.JsonMapper
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.TimeUnit

// `lab`이 바깥 세계(명령 실행, 시계, HTTP, Kafka)를 만나는 자리. 단계 함수는 이 인터페이스만 보고,
// 테스트는 가짜 구현을 끼운다.

/** 실행 자체가 실패했다. `lab run`은 종료 코드 2로 끝난다. */
class LabRunException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

data class CommandResult(val exitCode: Int, val output: String)

interface RunningProcess {
    fun isAlive(): Boolean

    /** 강제로 끝낸다 */
    fun destroy()

    /** 끝날 때까지 기다려 종료 코드를 돌려준다 */
    fun waitFor(): Int

    /** 끝나면 true. `timeoutMs` 안에 끝나지 않으면 false */
    fun waitFor(timeoutMs: Long): Boolean
}

interface CommandRunner {
    fun run(command: List<String>, env: Map<String, String> = emptyMap()): CommandResult

    fun start(command: List<String>, env: Map<String, String> = emptyMap()): RunningProcess
}

interface Pause {
    fun nowMs(): Long

    fun sleep(ms: Long)
}

object SystemPause : Pause {
    override fun nowMs(): Long = System.currentTimeMillis()

    override fun sleep(ms: Long) = Thread.sleep(ms)
}

/** mock 공급사의 관리용 API 중 실행기가 바꾸는 것(03 문서 6절) */
interface AdminApi {
    fun reset()

    fun chaos(sid: String, body: Map<String, Any>)
}

/** `audit-events` 토픽의 값을 처음부터 끝까지 읽는다 */
interface AuditSource {
    fun readAll(): List<String>
}

class SystemCommandRunner(private val workDir: Path) : CommandRunner {
    private fun builder(command: List<String>, env: Map<String, String>) =
        ProcessBuilder(command).directory(workDir.toFile()).redirectErrorStream(true).also { it.environment().putAll(env) }

    override fun run(command: List<String>, env: Map<String, String>): CommandResult {
        val p = builder(command, env).start()
        val out = p.inputStream.bufferedReader().readText()
        return CommandResult(p.waitFor(), out)
    }

    override fun start(command: List<String>, env: Map<String, String>): RunningProcess {
        val p = builder(command, env).redirectOutput(ProcessBuilder.Redirect.INHERIT).start()
        return object : RunningProcess {
            override fun isAlive() = p.isAlive

            override fun destroy() {
                p.destroyForcibly()
            }

            override fun waitFor() = p.waitFor()

            override fun waitFor(timeoutMs: Long) = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        }
    }
}

class HttpAdminApi(private val baseUrl: String, private val client: HttpClient = HttpClient.newHttpClient()) : AdminApi {
    private val mapper = JsonMapper.builder().build()

    override fun reset() {
        send(HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/admin/reset")).POST(HttpRequest.BodyPublishers.noBody()))
    }

    override fun chaos(sid: String, body: Map<String, Any>) {
        send(
            HttpRequest.newBuilder(URI.create("${baseUrl.trimEnd('/')}/admin/suppliers/$sid/chaos"))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))),
        )
    }

    private fun send(builder: HttpRequest.Builder) {
        val request = builder.timeout(Duration.ofSeconds(30)).build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            throw LabRunException("관리용 API 오류: ${request.method()} ${request.uri()} ${response.statusCode()} ${response.body()}")
        }
    }
}

/** `GET <url>`이 200이면 건강하다 */
fun httpHealthy(url: String, client: HttpClient = HttpClient.newHttpClient()): Boolean = try {
    client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.discarding())
        .statusCode() == 200
} catch (e: Exception) {
    false
}

class KafkaAuditSource(private val bootstrapServers: String, private val topic: String) : AuditSource {
    override fun readAll(): List<String> {
        val props = mapOf<String, Any>(
            ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to bootstrapServers,
            ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java.name,
            ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG to StringDeserializer::class.java.name,
            ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false,
        )
        KafkaConsumer<String, String>(props).use { consumer ->
            val partitions = consumer.partitionsFor(topic, Duration.ofSeconds(30)).map { TopicPartition(it.topic(), it.partition()) }
            consumer.assign(partitions)
            consumer.seekToBeginning(partitions)
            val end = consumer.endOffsets(partitions)
            val out = mutableListOf<String>()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
            while (partitions.any { consumer.position(it) < end.getValue(it) }) {
                if (System.nanoTime() > deadline) throw LabRunException("audit-events를 끝까지 읽지 못함")
                consumer.poll(Duration.ofMillis(500)).forEach { out += it.value() }
            }
            return out
        }
    }
}
