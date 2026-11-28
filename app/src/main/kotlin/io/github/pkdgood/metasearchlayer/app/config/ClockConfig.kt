package io.github.pkdgood.metasearchlayer.app.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

/** 시각은 이 Clock을 주입받아 읽는다. 테스트에서는 고정 시계로 바꾼다(00 문서의 기술 선택). */
@Configuration(proxyBeanMethods = false)
class ClockConfig {
    @Bean
    fun clock(): Clock = Clock.systemUTC()
}
