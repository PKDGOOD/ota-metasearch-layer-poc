package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.OptionPrice
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.StockState
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component
import java.time.Instant

/** 해시를 읽어 [SupplierStay]로 바꾼다. 공급사도 Kafka도 부르지 않는다. 숙소 수와 무관하게 파이프라인 한 번이다. */
@Component
class RedisPriceStore(private val redis: StringRedisTemplate) : PriceStore {

    override fun get(
        propertyId: PropertyId,
        stay: StayQuery,
        suppliers: List<SupplierId>,
    ): Map<SupplierId, SupplierStay> =
        getMany(listOf(propertyId), stay) { suppliers }[propertyId].orEmpty()

    override fun getMany(
        propertyIds: List<PropertyId>,
        stay: StayQuery,
        suppliersOf: (PropertyId) -> List<SupplierId>,
    ): Map<PropertyId, Map<SupplierId, SupplierStay>> {
        val targets = propertyIds.flatMap { pid -> suppliersOf(pid).map { sid -> pid to sid } }
        if (targets.isEmpty()) return propertyIds.associateWith { emptyMap() }

        val hashes = redis.executePipelined { connection ->
            targets.forEach { (pid, sid) ->
                connection.hashCommands().hGetAll(redis.stringSerializer.serialize(PriceKeys.of(pid, sid, stay))!!)
            }
            null
        }

        val found = targets.zip(hashes).mapNotNull { (target, raw) ->
            val (pid, sid) = target
            @Suppress("UNCHECKED_CAST")
            val fields = (raw as? Map<String, String>).orEmpty()
            parse(sid, fields)?.let { Triple(pid, sid, it) }
        }
        return propertyIds.associateWith { pid ->
            found.filter { it.first == pid }.associate { it.second to it.third }
        }
    }

    private fun parse(supplierId: SupplierId, fields: Map<String, String>): SupplierStay? {
        val byRateType = fields.keys.filter { it.startsWith("s:") }.associate { field ->
            val rateType = RateType(field.removePrefix("s:"))
            val (state, version, requestedAtMs) = fields.getValue(field).split("|")
            rateType to RateTypeStay(
                state = StockState.valueOf(state),
                version = version.toLong(),
                requestedAt = Instant.ofEpochMilli(requestedAtMs.toLong()),
                options = options(rateType, fields),
            )
        }
        return if (byRateType.isEmpty()) null else SupplierStay(supplierId, byRateType)
    }

    private fun options(rateType: RateType, fields: Map<String, String>): List<OptionPrice> {
        val prefix = "o:${rateType.value}:"
        return fields.filterKeys { it.startsWith(prefix) }.map { (field, value) ->
            val (roomTypeId, totalMinor, currency, version) = value.split("|")
            OptionPrice(
                roomTypeId = RoomTypeId(roomTypeId),
                optionId = OptionId(field.removePrefix(prefix)),
                rateType = rateType,
                totalMinor = totalMinor.toLong(),
                currency = currency,
                version = version.toLong(),
            )
        }.sortedBy { it.optionId.value }
    }
}
