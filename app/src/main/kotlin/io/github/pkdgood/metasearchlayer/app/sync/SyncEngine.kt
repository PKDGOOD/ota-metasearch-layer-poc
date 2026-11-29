package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.slf4j.LoggerFactory
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 공급사마다 일정 계산 주기와 워커 루프를 돌린다(07 문서 4절, 11절). 일하는 워커 수는 [WorkerSizer]가 정하고,
 * 번호가 그 수 이상인 루프는 일하지 않고 쉰다.
 */
class SyncEngine(
    private val supplierIds: List<SupplierId>,
    private val scheduler: UniformScheduler,
    private val worker: SyncWorker,
    private val props: SyncProperties,
    private val sizer: WorkerSizer,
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
        val workers = Executors.newFixedThreadPool((supplierIds.size * sizer.loopCount).coerceAtLeast(1), daemonThreads("sync-worker"))
        scheduleExecutor = schedules
        workerExecutor = workers
        for (sid in supplierIds) {
            schedules.scheduleWithFixedDelay({ scheduleOnce(sid) }, 0, props.scheduleIntervalMs, TimeUnit.MILLISECONDS)
            sizer.refresh(sid)
            repeat(sizer.loopCount) { index -> workers.execute { workLoop(sid, index) } }
        }
        log.info("[sync] 수집 시작: suppliers={} workerLoops={}", supplierIds.map { it.value }, sizer.loopCount)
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
            sizer.refresh(sid)
            scheduler.runOnce(sid)
        } catch (e: Throwable) {
            // 예외나 Error가 새면 주기 실행이 멈추므로 여기서 막는다.
            log.error("[sync] 일정 계산 실패: sid={} error={}", sid.value, e.toString(), e)
        }
    }

    private fun workLoop(sid: SupplierId, index: Int) {
        while (!Thread.currentThread().isInterrupted) {
            val pause = try {
                if (index >= sizer.current(sid)) SyncWorker.IDLE_PAUSE_MS else worker.runOnce(sid)
            } catch (e: InterruptedException) {
                return
            } catch (e: Throwable) {
                log.error("[sync] 워커 실패: sid={} error={}", sid.value, e.toString(), e)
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
