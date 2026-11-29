package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.app.sync.ChangeRates
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.data.redis.core.StringRedisTemplate

/**
 * 대상별 변경 빈도를 통계에서 구한다(07 문서 8절). 공급사 통계와 대상 통계를 한 파이프라인으로 읽는다.
 * [rateTypeCount]는 게이트웨이의 능력 선언에서 읽는 요금 유형 수다.
 */
class RedisChangeRates(
    private val redis: StringRedisTemplate,
    private val math: RateMath,
    private val rateTypeCount: (SupplierId) -> Int,
) : ChangeRates {
    override fun perSec(supplierId: SupplierId, propertyId: PropertyId, stay: StayQuery): Double =
        perSecMany(supplierId, stay, listOf(propertyId)).getValue(propertyId)

    override fun perSecMany(supplierId: SupplierId, stay: StayQuery, propertyIds: List<PropertyId>): Map<PropertyId, Double> {
        val keys = listOf(RateKeys.supplierSum(supplierId)) + propertyIds.map { RateKeys.target(supplierId, it, stay) }
        val fields = FIELDS.map { redis.stringSerializer.serialize(it) }.toTypedArray()
        val rows = redis.executePipelined { connection ->
            keys.forEach { connection.hashCommands().hMGet(redis.stringSerializer.serialize(it), *fields) }
            null
        }.map(::stats)

        val supplierStats = rows.first()
        val supplierRate = math.supplier(supplierStats.n, supplierStats.c, supplierStats.t)
        val count = rateTypeCount(supplierId)
        return propertyIds.zip(rows.drop(1)).associate { (pid, s) -> pid to math.target(count, s.n, s.c, s.t, supplierRate) }
    }

    private class Stats(val n: Double, val c: Double, val t: Double)

    private fun stats(row: Any?): Stats {
        val values = (row as? List<*>).orEmpty().map { (it as? String)?.toDoubleOrNull() ?: 0.0 }
        return if (values.size == 3) Stats(values[0], values[1], values[2]) else Stats(0.0, 0.0, 0.0)
    }

    private companion object {
        val FIELDS = listOf("n", "c", "t")
    }
}
