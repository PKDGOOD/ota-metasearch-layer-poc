package io.github.pkdgood.metasearchlayer.mocksupplier

import io.micrometer.core.instrument.Counter
import io.micrometer.core.instrument.Gauge
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.springframework.stereotype.Component
import java.time.Duration

/**
 * 03 문서 7절의 지표. 한도 준수(I2)의 근거는 `app`이 스스로 센 값이 아니라 여기서 센 값이다.
 *
 * - `mocksupplier_requests_total{sid, endpoint, outcome}`
 * - `mocksupplier_window_requests_max{sid}`: 지금까지 한 구간에 들어온 요청 수의 최댓값
 * - `mocksupplier_response_seconds{sid, endpoint}`: 히스토그램
 */
@Component
class MockMetrics(private val registry: MeterRegistry, runtimes: SupplierRuntimes) {
    init {
        for (runtime in runtimes.all()) {
            Gauge.builder("mocksupplier.window.requests.max", runtime.limiter) { it.windowMax.toDouble() }
                .tag("sid", runtime.profile.id)
                .register(registry)
        }
    }

    /** 요청 하나를 센다. 상태 코드를 outcome 라벨로 옮긴다. 목록에 없는 상태는 세지 않는다. */
    fun record(sid: String, endpoint: String, status: Int, elapsedNanos: Long) {
        record(sid, endpoint, OUTCOMES[status] ?: return, elapsedNanos)
    }

    /** 요청 하나를 뜻(outcome)으로 센다. 방언 B는 오류도 200으로 답하므로 상태 코드로 구분할 수 없다. */
    fun record(sid: String, endpoint: String, outcome: String, elapsedNanos: Long) {
        Counter.builder("mocksupplier.requests")
            .tags("sid", sid, "endpoint", endpoint, "outcome", outcome)
            .register(registry).increment()
        Timer.builder("mocksupplier.response")
            .tags("sid", sid, "endpoint", endpoint)
            .publishPercentileHistogram()
            .minimumExpectedValue(Duration.ofMillis(1))
            .maximumExpectedValue(Duration.ofSeconds(30))
            .register(registry).record(Duration.ofNanos(elapsedNanos))
    }

    private companion object {
        val OUTCOMES = mapOf(200 to "ok", 429 to "rate_limited", 503 to "unavailable", 401 to "unauthorized", 400 to "bad_request")
    }
}
