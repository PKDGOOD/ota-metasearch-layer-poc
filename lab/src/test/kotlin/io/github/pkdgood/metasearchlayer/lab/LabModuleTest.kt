package io.github.pkdgood.metasearchlayer.lab

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LabModuleTest {
    @Test
    fun `lab 모듈의 테스트가 돈다`() {
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(25)
    }
}
