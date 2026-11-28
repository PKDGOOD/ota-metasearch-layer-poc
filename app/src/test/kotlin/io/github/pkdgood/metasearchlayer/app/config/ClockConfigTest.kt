package io.github.pkdgood.metasearchlayer.app.config

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.time.Clock
import java.time.ZoneOffset

@SpringBootTest
class ClockConfigTest(@Autowired private val clock: Clock) {
    @Test
    fun `애플리케이션 컨텍스트가 뜨고 UTC 시계를 주입한다`() {
        assertThat(clock.zone).isEqualTo(ZoneOffset.UTC)
    }
}
