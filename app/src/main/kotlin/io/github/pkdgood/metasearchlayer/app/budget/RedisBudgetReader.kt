package io.github.pkdgood.metasearchlayer.app.budget

import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.slf4j.LoggerFactory
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock

/**
 * 예산을 쓰지 않고 읽는다(04 문서 4절). 실효 한도는 해시에서 읽고, Lua를 실행하지 않으므로 회복이 아직 반영되지 않은 값일 수 있다.
 * 차단 중인지는 `app`의 시계로 가른다. Redis에 닿지 않으면 능력 선언의 상한으로 계산한다.
 */
class RedisBudgetReader(
    private val redis: StringRedisTemplate,
    private val paramsOf: (SupplierId) -> BudgetParams,
    private val clock: Clock,
) : BudgetReader {
    override fun backgroundRatePerSec(supplierId: SupplierId): Double {
        val params = paramsOf(supplierId)
        val (effective, blockedUntilMs) = try {
            val fields = redis.opsForHash<String, String>()
                .multiGet(RedisBudgetAcquirer.budgetKey(supplierId), listOf("effectivePermits", "blockedUntilMs"))
            (fields[0]?.toIntOrNull() ?: params.permits) to (fields[1]?.toLongOrNull() ?: 0L)
        } catch (e: Exception) {
            log.warn("[budget] 실효 한도 읽기 실패: sid={} error={}", supplierId.value, e.toString())
            params.permits to 0L
        }
        if (blockedUntilMs > clock.millis()) return 0.0
        return params.ratePerSec(effective.coerceIn(1, params.permits)) * params.backgroundShare
    }

    private companion object {
        val log = LoggerFactory.getLogger(RedisBudgetReader::class.java)
    }
}
