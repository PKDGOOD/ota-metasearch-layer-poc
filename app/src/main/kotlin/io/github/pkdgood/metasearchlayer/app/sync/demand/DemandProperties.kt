package io.github.pkdgood.metasearchlayer.app.sync.demand

import io.github.pkdgood.metasearchlayer.app.sync.DemandChannel
import org.springframework.boot.context.properties.ConfigurationProperties

/** 07 문서 5절의 `metasearchlayer.sync.demand`. 가중치와 반감기는 초안 값이다. */
@ConfigurationProperties("metasearchlayer.sync.demand")
data class DemandProperties(
    val halfLifeMs: Long = 1_800_000,
    val clientCapPerMinute: Int = 60,
    val weights: Map<DemandChannel, Double> = mapOf(
        DemandChannel.LIST to 1.0,
        DemandChannel.DETAIL to 2.0,
        DemandChannel.PARTNER to 0.5,
    ),
) {
    init {
        require(halfLifeMs > 0) { "half-life-ms는 0보다 커야 한다: $halfLifeMs" }
        require(clientCapPerMinute >= 1) { "client-cap-per-minute는 1 이상이어야 한다: $clientCapPerMinute" }
        DemandChannel.entries.forEach { require(weights.containsKey(it)) { "weights에 $it 가 없다" } }
    }

    fun weight(channel: DemandChannel): Double = weights.getValue(channel)
}
