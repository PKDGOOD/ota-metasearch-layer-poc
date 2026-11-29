package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Clock

/**
 * 수집 대기열(`items`)에서 숙소를 꺼내고 되돌린다(09 문서 6절). 수집 워커와 같은 `sync_pop.lua`와 되돌리기를 쓰므로
 * 같은 숙소가 워커와 끼워 싣기에 함께 꺼내지지 않는다.
 */
class RedisPiggybackQueue(
    private val queue: SyncQueue,
    private val props: SyncProperties,
    private val clock: Clock,
) : PiggybackQueue {
    override fun take(supplierId: SupplierId, stay: StayQuery, count: Int, exclude: PropertyId): List<PropertyId> {
        if (count <= 0) return emptyList()
        val popped = queue.pop(supplierId, stay.key, count)
        // 대상 숙소는 이번 호출에 실리므로 돌려주지 않는다. 버린 만큼 하나 더 꺼내 count를 채운다.
        if (exclude !in popped) return popped
        return popped.filter { it != exclude } + queue.pop(supplierId, stay.key, 1).filter { it != exclude }
    }

    override fun giveBack(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>) {
        if (propertyIds.isEmpty()) return
        queue.requeue(supplierId, stay.key, propertyIds, clock.millis() + props.retryDelayMs)
    }
}

/** `sync.enabled`와 무관하게 둔다. 상세 재조회(`app.detail`)가 수집을 끈 실험에서도 부를 수 있어야 한다. */
@Configuration(proxyBeanMethods = false)
class PiggybackConfig {
    @Bean
    fun piggybackQueue(redis: StringRedisTemplate, props: SyncProperties, clock: Clock): PiggybackQueue =
        RedisPiggybackQueue(SyncQueue(redis), props, clock)
}
