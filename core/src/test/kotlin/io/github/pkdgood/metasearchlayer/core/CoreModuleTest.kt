package io.github.pkdgood.metasearchlayer.core

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class CoreModuleTest {
    @Test
    fun `core 모듈의 테스트가 돈다`() {
        assertThat(KotlinVersion.CURRENT.isAtLeast(2, 4)).isTrue()
    }
}
