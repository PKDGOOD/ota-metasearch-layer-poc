package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.app.support.IntegrationTestBase
import io.github.pkdgood.metasearchlayer.core.model.Occupancy
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.LocalDate
import java.util.concurrent.Executors

/**
 * 파이프라인은 전용 연결을 쓴다. 풀이 없으면 호출마다 연결을 새로 열고 닫아,
 * 버스트에서 임시 포트가 바닥났다(보고서 7.3절). 연결을 다시 쓰는지 본다.
 */
class RedisConnectionReuseTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    private val store = RedisPriceStore(redis)
    private val stay = StayQuery(LocalDate.parse("2027-01-10"), 2, Occupancy(2, 0))
    private val ids = (1..20).map { PropertyId("p-reuse-$it") }

    private fun connectionsReceived(): Long =
        redis.execute { it.serverCommands().info("stats") }!!
            .getProperty("total_connections_received").toLong()

    private fun readOnce() = store.getMany(ids, stay) { listOf(SupplierId("S1")) }

    @Test
    fun `파이프라인 읽기 300번은 새 연결을 풀 크기 이하로만 연다`() {
        readOnce()
        val before = connectionsReceived()

        repeat(300) { readOnce() }

        assertThat(connectionsReceived() - before).isLessThanOrEqualTo(POOL_MAX)
    }

    @Test
    fun `동시에 32개 스레드가 파이프라인을 읽어도 새 연결은 풀 크기 이하다`() {
        readOnce()
        val before = connectionsReceived()

        Executors.newFixedThreadPool(32).use { pool ->
            (1..32).map { pool.submit { repeat(20) { readOnce() } } }.forEach { it.get() }
        }

        assertThat(connectionsReceived() - before).isLessThanOrEqualTo(POOL_MAX)
    }

    private companion object {
        const val POOL_MAX = 16L
    }
}
