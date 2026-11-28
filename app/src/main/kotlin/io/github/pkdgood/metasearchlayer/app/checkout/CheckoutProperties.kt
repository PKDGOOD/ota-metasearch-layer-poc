package io.github.pkdgood.metasearchlayer.app.checkout

import org.springframework.boot.context.properties.ConfigurationProperties

@ConfigurationProperties("metasearchlayer.checkout")
data class CheckoutProperties(
    /** 공급사 가격 확인 호출의 제한 시간 */
    val timeoutMs: Long = 5000,
)
