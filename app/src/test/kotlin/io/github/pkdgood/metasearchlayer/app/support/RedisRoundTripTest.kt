package io.github.pkdgood.metasearchlayer.app.support

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.data.redis.core.StringRedisTemplate
import java.util.UUID

class RedisRoundTripTest(
    @Autowired private val redis: StringRedisTemplate,
) : IntegrationTestBase() {
    @Test
    fun `베이스의 Redis에 쓴 값을 다시 읽는다`() {
        val key = "support-test:${UUID.randomUUID()}"

        redis.opsForValue().set(key, "hello")
        val read = redis.opsForValue().get(key)

        assertThat(read).isEqualTo("hello")
    }

    @Test
    fun `없는 키를 읽으면 null이다`() {
        val read = redis.opsForValue().get("support-test:missing:${UUID.randomUUID()}")

        assertThat(read).isNull()
    }
}
