package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.slf4j.LoggerFactory
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** 공급사마다 일정 계산 주기와 워커 [SyncProperties.workers]개를 돌린다. */
class SyncEngine(
    private val supplierIds: List<SupplierId>,
    private val scheduler: UniformScheduler,
    private val worker: SyncWorker,
    private val props: SyncProperties,
) {
    private val log = LoggerFactory.getLogger(SyncEngine::class.java)

    @Volatile
    private var scheduleExecutor: ScheduledExecutorService? = null

    @Volatile
    private var workerExecutor: ExecutorService? = null

    @Synchronized
    fun start() {
        if (scheduleExecutor != null) return
        val schedules = Executors.newScheduledThreadPool(supplierIds.size.coerceAtLeast(1), daemonThreads("sync-schedule"))
        val workers = Executors.newFixedThreadPool((supplierIds.size * props.workers).coerceAtLeast(1), daemonThreads("sync-worker"))
        scheduleExecutor = schedules
        workerExecutor = workers
        for (sid in supplierIds) {
            schedules.scheduleWithFixedDelay({ scheduleOnce(sid) }, 0, props.scheduleIntervalMs, TimeUnit.MILLISECONDS)
            repeat(props.workers) { workers.execute { workLoop(sid) } }
        }
        log.info("[sync] 수집 시작: suppliers={} workers={}", supplierIds.map { it.value }, props.workers)
    }

    @Synchronized
    fun stop() {
        scheduleExecutor?.shutdownNow()
        workerExecutor?.shutdownNow()
        scheduleExecutor?.awaitTermination(5, TimeUnit.SECONDS)
        workerExecutor?.awaitTermination(5, TimeUnit.SECONDS)
        scheduleExecutor = null
        workerExecutor = null
    }

    private fun scheduleOnce(sid: SupplierId) {
        try {
            scheduler.runOnce(sid)
        } catch (e: Exception) {
            // 예외가 새면 주기 실행이 멈추므로 여기서 막는다.
            log.warn("[sync] 일정 계산 실패: sid={} error={}", sid.value, e.toString())
        }
    }

    private fun workLoop(sid: SupplierId) {
        while (!Thread.currentThread().isInterrupted) {
            val pause = try {
                worker.runOnce(sid)
            } catch (e: Exception) {
                log.warn("[sync] 워커 실패: sid={} error={}", sid.value, e.toString())
                SyncWorker.ERROR_PAUSE_MS
            }
            if (pause > 0) {
                try {
                    Thread.sleep(pause)
                } catch (e: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun daemonThreads(prefix: String): java.util.concurrent.ThreadFactory {
        val n = AtomicInteger()
        return java.util.concurrent.ThreadFactory { r -> Thread(r, "$prefix-${n.incrementAndGet()}").apply { isDaemon = true } }
    }
}
