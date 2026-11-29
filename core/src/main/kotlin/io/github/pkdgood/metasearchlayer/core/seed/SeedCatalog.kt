package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.RegionId
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierIdMapping
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef
import java.math.BigInteger

/** 박수 규칙. 규칙이 없는 옵션은 null. */
enum class LosRule {
    /** 3박 이상이면 10% 할인 */
    DISCOUNT_FROM_3_NIGHTS,

    /** 최소 2박. 1박 조회는 판매 불가 */
    MIN_2_NIGHTS,
}

data class OptionSeed(
    val optionId: OptionId,
    val roomTypeId: RoomTypeId,
    /** 성인 + 아동 정원. 2..6 */
    val capacity: Int,
    val losRule: LosRule?,
    /** 1박 기준값. 통화 최소 단위. 3만 ~ 40만 */
    val referenceMinor: Long,
    /** 요금 유형 B의 총액이 A의 총액에 곱해지는 값. 0.92 ~ 1.05 */
    val rateBFactor: Double,
)

data class RoomSeed(val roomTypeId: RoomTypeId, val options: List<OptionSeed>)

/**
 * 시드에서 만든 카탈로그. 같은 [SeedConfig]면 언제 어디서 만들어도 같다.
 * 숙소 목록은 메모리에 올리고, 객실과 옵션은 해시에서 그때그때 계산한다.
 */
class SeedCatalog(val config: SeedConfig) : Catalog, SupplierIdMapping {
    private val propertyList: List<PropertyInfo>
    private val byRegion: Map<RegionId, List<PropertyInfo>>
    private val bySupplier: Map<SupplierId, List<PropertyId>>
    private val regionIds: List<RegionId> = List(config.regions) { regionId(it) }
    private val supplierKeys: Map<SupplierId, SupplierKey> =
        config.suppliers.associate { it.id to SupplierKey.of(config.seed, it.id) }

    init {
        val regionOfProperty = assignRegions()
        val rankOfProperty = assignRanks(regionOfProperty)
        val subRegionOfProperty = assignSubRegions(regionOfProperty)
        propertyList = List(config.properties) { n ->
            PropertyInfo(
                id = propertyId(n),
                name = "숙소 ${propertyId(n).value}",
                regionId = regionIds[regionOfProperty[n]],
                starRating = SeedHash.int(config.seed, "star", 1, 5, n.toLong()),
                reviewScore = 2.0 + Math.round(SeedHash.unit(config.seed, "review", n.toLong()) * 30) / 10.0,
                rank = rankOfProperty[n],
                suppliers = suppliersOf(n),
                subRegionId = SubRegionId("${regionIds[regionOfProperty[n]].value}-s%02d".format(subRegionOfProperty[n])),
            )
        }
        byRegion = propertyList.groupBy { it.regionId }.mapValues { (_, list) -> list.sortedBy { it.rank } }
        bySupplier = config.suppliers.associate { s ->
            s.id to propertyList.filter { s.id in it.suppliers }.map { it.id }
        }
    }

    override fun property(id: PropertyId): PropertyInfo? = propertyNumber(id.value)?.let { propertyList.getOrNull(it) }

    override fun propertiesInRegion(regionId: RegionId): List<PropertyInfo> = byRegion[regionId].orEmpty()

    override fun propertiesOfSupplier(supplierId: SupplierId): List<PropertyId> = bySupplier[supplierId].orEmpty()

    override fun regions(): List<RegionId> = regionIds

    /** 지역에 속한 숙소 수. 인기 가중치 계산에 쓴다. */
    fun regionSize(regionId: RegionId): Int = byRegion[regionId]?.size ?: 0

    fun rooms(propertyId: PropertyId): List<RoomSeed> {
        val n = propertyNumber(propertyId.value)?.takeIf { it < config.properties } ?: return emptyList()
        return (1..roomCount(n)).map { r -> room(n, r) }
    }

    /** 서비스 쪽 옵션 ID로 옵션을 찾는다. 없는 옵션이면 null. */
    fun option(optionId: OptionId): OptionSeed? {
        val m = OPTION_ID.matchEntire(optionId.value) ?: return null
        val n = m.groupValues[1].toInt()
        val r = m.groupValues[2].toInt()
        val o = m.groupValues[3].toInt()
        if (n >= config.properties || r !in 1..roomCount(n) || o !in 1..optionCount(n, r)) return null
        return optionSeed(n, r, o)
    }

    // --- 공급사 쪽 ID 변환 ---

    override fun toSupplier(supplierId: SupplierId, propertyId: PropertyId): String? {
        val key = supplierKeys[supplierId] ?: return null
        val n = propertyNumber(propertyId.value)?.takeIf { it < config.properties } ?: return null
        if (supplierId !in propertyList[n].suppliers) return null
        return "${supplierId.value.lowercase()}-h-${key.scramble(n)}"
    }

    override fun toService(supplierId: SupplierId, supplierPropertyId: String): PropertyId? {
        val key = supplierKeys[supplierId] ?: return null
        val prefix = "${supplierId.value.lowercase()}-h-"
        if (!supplierPropertyId.startsWith(prefix)) return null
        val scrambled = supplierPropertyId.removePrefix(prefix).toLongOrNull() ?: return null
        val n = key.unscramble(scrambled) ?: return null
        if (n >= config.properties || supplierId !in propertyList[n].suppliers) return null
        // 앞자리 0이나 부호가 붙은 다른 표기는 같은 ID로 보지 않는다
        return propertyId(n).takeIf { toSupplier(supplierId, it) == supplierPropertyId }
    }

    override fun toSupplierOption(supplierId: SupplierId, optionId: OptionId): SupplierOptionRef? {
        val m = OPTION_ID.matchEntire(optionId.value) ?: return null
        if (option(optionId) == null) return null
        val hotel = toSupplier(supplierId, PropertyId("p${m.groupValues[1]}")) ?: return null
        return SupplierOptionRef(hotel, "rm${m.groupValues[2]}", "rt${m.groupValues[3]}")
    }

    override fun toServiceOption(supplierId: SupplierId, ref: SupplierOptionRef): Pair<RoomTypeId, OptionId>? {
        val property = toService(supplierId, ref.propertyId) ?: return null
        val r = ROOM_REF.matchEntire(ref.roomId)?.groupValues?.get(1) ?: return null
        val o = RATE_REF.matchEntire(ref.rateId)?.groupValues?.get(1) ?: return null
        val roomType = RoomTypeId("${property.value}-r$r")
        val optionId = OptionId("${roomType.value}-o$o")
        return option(optionId)?.let { roomType to optionId }
    }

    // --- 내부 ---

    private fun assignRegions(): IntArray {
        val regions = config.regions
        val cumulative = DoubleArray(regions)
        var sum = 0.0
        for (k in 0 until regions) {
            sum += 1.0 / (k + 1)
            cumulative[k] = sum
        }
        return IntArray(config.properties) { n ->
            if (n < regions) {
                n // 모든 지역에 숙소가 하나는 있게 한다
            } else {
                val target = SeedHash.unit(config.seed, "region", n.toLong()) * sum
                var k = cumulative.binarySearch(target)
                if (k < 0) k = -k - 1
                k.coerceAtMost(regions - 1)
            }
        }
    }

    /**
     * 하위 지역 번호(1부터). 지역마다 `min(8, 1 + 지역 숙소 수 ÷ 100)`개로 나누고, 숙소는 해시로 고르게 배정한다(03 문서).
     * 다른 값과 다른 해시 종류를 써서 기존 배정(지역, 순위, 등급, 공급사)을 바꾸지 않는다.
     */
    private fun assignSubRegions(regionOfProperty: IntArray): IntArray {
        val sizes = IntArray(config.regions)
        regionOfProperty.forEach { sizes[it]++ }
        return IntArray(regionOfProperty.size) { n ->
            val count = minOf(8, 1 + sizes[regionOfProperty[n]] / 100)
            SeedHash.int(config.seed, "subRegion", 1, count, n.toLong())
        }
    }

    private fun assignRanks(regionOfProperty: IntArray): IntArray {
        val ranks = IntArray(config.properties)
        val members = HashMap<Int, MutableList<Int>>()
        regionOfProperty.forEachIndexed { n, region -> members.getOrPut(region) { mutableListOf() }.add(n) }
        for (list in members.values) {
            list.sortedWith(compareBy({ SeedHash.hash(config.seed, "rank", it.toLong()) }, { it }))
                .forEachIndexed { rank, n -> ranks[n] = rank }
        }
        return ranks
    }

    private fun suppliersOf(n: Int): List<SupplierId> {
        val selling = config.suppliers.filter {
            SeedHash.unit(config.seed, "sells", n.toLong(), SeedHash.fnv(it.id.value)) < it.share
        }
        if (selling.isNotEmpty()) return selling.map { it.id }
        return listOf(config.suppliers[n % config.suppliers.size].id)
    }

    private fun roomCount(n: Int): Int {
        val u = SeedHash.unit(config.seed, "rooms", n.toLong())
        var acc = 0.0
        for ((i, w) in ROOM_COUNT_WEIGHTS.withIndex()) {
            acc += w
            if (u < acc) return i + 1
        }
        return ROOM_COUNT_WEIGHTS.size
    }

    private fun optionCount(n: Int, r: Int): Int = SeedHash.int(config.seed, "options", 1, 4, n.toLong(), r.toLong())

    private fun room(n: Int, r: Int): RoomSeed {
        val roomType = RoomTypeId("${propertyId(n).value}-r${two(r)}")
        return RoomSeed(roomType, (1..optionCount(n, r)).map { o -> optionSeed(n, r, o) })
    }

    private fun optionSeed(n: Int, r: Int, o: Int): OptionSeed {
        val parts = longArrayOf(n.toLong(), r.toLong(), o.toLong())
        val roomType = RoomTypeId("${propertyId(n).value}-r${two(r)}")
        val losRule = if (SeedHash.unit(config.seed, "los", *parts) < config.losRuleRatio) {
            if (SeedHash.hash(config.seed, "losKind", *parts) and 1L == 0L) LosRule.DISCOUNT_FROM_3_NIGHTS else LosRule.MIN_2_NIGHTS
        } else {
            null
        }
        return OptionSeed(
            optionId = OptionId("${roomType.value}-o${two(o)}"),
            roomTypeId = roomType,
            capacity = SeedHash.int(config.seed, "capacity", 2, 6, *parts),
            losRule = losRule,
            referenceMinor = 30_000L + (SeedHash.unit(config.seed, "reference", *parts) * 370_000).toLong(),
            rateBFactor = 0.92 + SeedHash.unit(config.seed, "rateB", *parts) * 0.13,
        )
    }

    /** 숙소 번호를 공급사별로 뒤섞는 일대일 대응. 서비스 쪽 ID와 겉보기에 무관하다. */
    private class SupplierKey(private val multiplier: Long, private val offset: Long) {
        private val inverse: Long = BigInteger.valueOf(multiplier).modInverse(BigInteger.valueOf(MODULUS)).toLong()

        fun scramble(n: Int): Long = (n * multiplier + offset) % MODULUS

        fun unscramble(value: Long): Int? {
            if (value !in 0 until MODULUS) return null
            val n = ((value - offset) % MODULUS + MODULUS) % MODULUS * inverse % MODULUS
            return n.takeIf { it < 1_000_000 }?.toInt()
        }

        companion object {
            /** 10^6보다 큰 소수 */
            private const val MODULUS = 1_000_003L

            fun of(seed: Long, id: SupplierId): SupplierKey {
                val k = SeedHash.fnv(id.value)
                val multiplier = 1 + Math.floorMod(SeedHash.hash(seed, "idMul", k), MODULUS - 1)
                val offset = Math.floorMod(SeedHash.hash(seed, "idAdd", k), MODULUS)
                return SupplierKey(multiplier, offset)
            }
        }
    }

    companion object {
        private val OPTION_ID = Regex("""p(\d{6})-r(\d{2})-o(\d{2})""")
        private val ROOM_REF = Regex("""rm(\d{2})""")
        private val RATE_REF = Regex("""rt(\d{2})""")
        private val PROPERTY_ID = Regex("""p(\d{6})""")

        /** 객실 수 1..8의 비율. 대부분 3~5개다. */
        private val ROOM_COUNT_WEIGHTS = doubleArrayOf(0.05, 0.10, 0.20, 0.25, 0.20, 0.10, 0.06, 0.04)

        private fun propertyId(n: Int) = PropertyId("p%06d".format(n))
        private fun regionId(k: Int) = RegionId("rg%03d".format(k))
        private fun two(i: Int) = "%02d".format(i)
        private fun propertyNumber(id: String): Int? = PROPERTY_ID.matchEntire(id)?.groupValues?.get(1)?.toInt()
    }
}
