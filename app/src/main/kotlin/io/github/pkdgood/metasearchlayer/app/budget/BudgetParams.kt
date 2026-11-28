package io.github.pkdgood.metasearchlayer.app.budget

/** 토큰 버킷 설정값(04 문서 1절). */
data class BudgetParams(
    val ratePerSec: Double,
    val burst: Int,
    val checkoutFloor: Int,
)
