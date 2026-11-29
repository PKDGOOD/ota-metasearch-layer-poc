package io.github.pkdgood.metasearchlayer.app.detail

import org.slf4j.LoggerFactory
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** 제한 시간이 있는 단계의 결과. 시간 안에 끝나지 못하면 [TimedOut]이고 그 단계는 건너뛴 것으로 본다. */
sealed interface Staged<out T> {
    data class Done<T>(val value: T) : Staged<T>

    data object TimedOut : Staged<Nothing>
}

/** 요청 스레드의 Redis 단계에 제한 시간을 거는 실행기. 시간이 지나면 기다리기를 멈추고 단계는 뒤에서 끝까지 간다. */
internal object BoundedCall {
    private val pool = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("detail-stage-", 0).factory())

    fun <T> run(timeoutNanos: Long, block: () -> T): Staged<T> {
        if (timeoutNanos <= 0) return Staged.TimedOut
        val future = CompletableFuture.supplyAsync(block, pool)
        return try {
            Staged.Done(future.get(timeoutNanos, TimeUnit.NANOSECONDS))
        } catch (e: TimeoutException) {
            Staged.TimedOut
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Staged.TimedOut
        }
    }
}

/**
 * 요청 하나의 마감(09 문서 3절). 요청을 받은 때 `t0`부터 `D = t0 + wait-cap-ms`, `D' = D + tail-ms`.
 * 재조회를 기다리는 것은 [waitUntilNanos](D)까지이고, Redis 단계는 남은 시간(`D' − 지금`)을 제한 시간으로 쓴다.
 * 단계별 경과 시간을 모아 두었다가 `wait-cap-ms + 100ms`를 넘기면 [warnIfOver]로 남긴다.
 */
class RequestDeadline(private val startedNanos: Long, private val props: DetailProperties) {
    val waitUntilNanos: Long = startedNanos + TimeUnit.MILLISECONDS.toNanos(props.waitCapMs)
    private val tailUntilNanos: Long = waitUntilNanos + TimeUnit.MILLISECONDS.toNanos(props.tailMs)
    private val stages = ArrayList<String>()

    /** 남은 시간 안에 [block]이 끝나지 않으면 [Staged.TimedOut]. 이미 마감이 지났으면 부르지 않는다. */
    fun <T> stage(name: String, block: () -> T): Staged<T> {
        val begin = System.nanoTime()
        try {
            return BoundedCall.run(tailUntilNanos - begin, block)
        } finally {
            mark(name, begin)
        }
    }

    /** 단계 하나의 경과 시간을 남긴다 */
    fun mark(name: String, beginNanos: Long) {
        stages += "$name=${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beginNanos)}ms"
    }

    fun warnIfOver(requestId: String) {
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedNanos)
        if (elapsedMs > props.waitCapMs + OVER_MARGIN_MS) {
            log.warn("[detail] 상한 초과: requestId={} elapsedMs={} stages={}", requestId, elapsedMs, stages.joinToString(","))
        }
    }

    private companion object {
        const val OVER_MARGIN_MS = 100L
        val log = LoggerFactory.getLogger(RequestDeadline::class.java)
    }
}
