package io.github.pkdgood.metasearchlayer.app.gateway

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

/** 04 문서 5.2절, 10 문서 3.5절. 어기면 기동이 실패한다. */
@ConfigurationProperties("metasearchlayer.gateway.bulkhead")
data class BulkheadProperties(
    /** 공급사 하나에 이 인스턴스가 동시에 낼 수 있는 호출 수. 수집 워커 상한(`sync.workers-max`)과 같다. */
    val threads: Int = 64,
    val threadsBySupplier: Map<String, Int> = emptyMap(),
    /** 부르는 쪽이 `request.timeout`에 더해 기다리는 여유 */
    val graceMs: Long = 500,
) {
    init {
        require(threads >= 1) { "gateway.bulkhead.threads는 1 이상이어야 한다: $threads" }
        threadsBySupplier.forEach { (sid, n) ->
            require(n >= 1) { "gateway.bulkhead.threads-by-supplier.${sid}는 1 이상이어야 한다: $n" }
        }
        require(graceMs >= 0) { "gateway.bulkhead.grace-ms는 0 이상이어야 한다: $graceMs" }
    }

    val grace: Duration get() = Duration.ofMillis(graceMs)

    fun threadsOf(supplierId: SupplierId): Int = threadsBySupplier[supplierId.value] ?: threads
}
