package io.github.pkdgood.metasearchlayer.core.seed

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierOptionRef
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test

class SeedCatalogTest {
    private val s1 = SupplierId("S1")
    private val s2 = SupplierId("S2")
    private val single = SeedConfig(seed = 7, properties = 2000)
    private val double = SeedConfig(
        seed = 7, properties = 2000,
        suppliers = listOf(SupplierSeed(s1, 0.65), SupplierSeed(s2, 0.65)),
    )

    @Test
    fun `같은 시드로 두 번 만든 카탈로그는 숙소, 객실, 옵션, 매핑이 모두 같다`() {
        val a = SeedCatalog(double)
        val b = SeedCatalog(double)

        assertThat(b.regions()).isEqualTo(a.regions())
        for (region in a.regions()) assertThat(b.propertiesInRegion(region)).isEqualTo(a.propertiesInRegion(region))
        for (p in a.propertiesOfSupplier(s1).take(100)) {
            assertThat(b.rooms(p)).isEqualTo(a.rooms(p))
            assertThat(b.toSupplier(s1, p)).isEqualTo(a.toSupplier(s1, p))
        }
    }

    @Test
    fun `시드가 다르면 카탈로그가 다르다`() {
        val a = SeedCatalog(single)
        val b = SeedCatalog(single.copy(seed = 8))

        val order = { c: SeedCatalog -> c.propertiesInRegion(c.regions()[0]).map { it.id } }
        assertThat(order(a)).isNotEqualTo(order(b))
    }

    @Test
    fun `지역 안 추천 순위는 0부터 빈틈없이 유일하고 rank 오름차순으로 나온다`() {
        val catalog = SeedCatalog(single)

        for (region in catalog.regions()) {
            val ranks = catalog.propertiesInRegion(region).map { it.rank }
            assertThat(ranks).isEqualTo(ranks.indices.toList())
        }
    }

    @Test
    fun `지역 수는 설정을 따르고 모든 지역에 숙소가 있으며 크기가 고르지 않다`() {
        val catalog = SeedCatalog(single)
        val sizes = catalog.regions().map { catalog.propertiesInRegion(it).size }

        assertThat(catalog.regions()).hasSize(single.regions)
        assertThat(sizes).allMatch { it >= 1 }
        assertThat(sizes.sum()).isEqualTo(single.properties)
        assertThat(sizes.max()).isGreaterThan(sizes.min() * 3)
    }

    @Test
    fun `숙소 ID, 등급, 평점이 범위 안에 있다`() {
        val catalog = SeedCatalog(single)

        val all = catalog.regions().flatMap { catalog.propertiesInRegion(it) }
        assertThat(all.map { it.id.value }).allMatch { it.matches(Regex("p\\d{6}")) }
        assertThat(all).allMatch { it.starRating in 1..5 && it.reviewScore in 2.0..5.0 }
        assertThat(catalog.property(PropertyId("p000123"))?.id).isEqualTo(PropertyId("p000123"))
        assertThat(catalog.property(PropertyId("p999999"))).isNull()
    }

    @Test
    fun `공급사가 하나이고 비율이 1이면 모든 숙소를 그 공급사가 판다`() {
        val catalog = SeedCatalog(single)

        assertThat(catalog.propertiesOfSupplier(s1)).hasSize(single.properties)
        assertThat(catalog.propertiesOfSupplier(s2)).isEmpty()
    }

    @Test
    fun `공급사가 둘이면 숙소마다 하나 이상이 팔고 일부는 둘 다 판다`() {
        val catalog = SeedCatalog(double)

        val all = catalog.regions().flatMap { catalog.propertiesInRegion(it) }
        assertThat(all).allMatch { it.suppliers.isNotEmpty() }
        val both = all.count { it.suppliers.size == 2 }
        assertThat(both.toDouble() / all.size).isBetween(0.30, 0.55)
    }

    @Test
    fun `객실은 1~8개이고 대부분 3~5개다`() {
        val catalog = SeedCatalog(single)

        val counts = catalog.propertiesOfSupplier(s1).map { catalog.rooms(it).size }
        assertThat(counts).allMatch { it in 1..8 }
        assertThat(counts.count { it in 3..5 }.toDouble() / counts.size).isGreaterThan(0.55)
    }

    @Test
    fun `옵션은 객실마다 1~4개이고 정원은 2~6이며 ID가 규칙을 따른다`() {
        val catalog = SeedCatalog(single)

        val room = catalog.rooms(PropertyId("p000010")).first()
        assertThat(room.roomTypeId.value).isEqualTo("p000010-r01")
        assertThat(room.options).hasSizeBetween(1, 4)
        assertThat(room.options.first().optionId.value).isEqualTo("p000010-r01-o01")
        val options = catalog.propertiesOfSupplier(s1).take(200).flatMap { p -> catalog.rooms(p).flatMap { it.options } }
        assertThat(options).allMatch { it.capacity in 2..6 && it.referenceMinor in 30_000..400_000 }
        assertThat(options.map { it.rateBFactor }).allMatch { it in 0.92..1.05 }
    }

    @Test
    fun `박수 규칙이 있는 옵션의 비율이 설정과 비슷하고 두 종류가 모두 나온다`() {
        val catalog = SeedCatalog(single)

        val options = catalog.propertiesOfSupplier(s1).flatMap { p -> catalog.rooms(p).flatMap { it.options } }
        val ratio = options.count { it.losRule != null }.toDouble() / options.size
        assertThat(ratio).isBetween(0.16, 0.24)
        assertThat(options.mapNotNull { it.losRule }.toSet()).containsExactlyInAnyOrder(*LosRule.entries.toTypedArray())
    }

    @Test
    fun `option은 rooms가 돌려주는 옵션과 같고 없는 옵션은 null이다`() {
        val catalog = SeedCatalog(single)

        val expected = catalog.rooms(PropertyId("p000042")).flatMap { it.options }
        expected.forEach { assertThat(catalog.option(it.optionId)).isEqualTo(it) }
        assertThat(catalog.option(OptionId("p000042-r09-o01"))).isNull()
        assertThat(catalog.option(OptionId("p000042-r01-o05"))).isNull()
        assertThat(catalog.option(OptionId("garbage"))).isNull()
    }

    @Test
    fun `공급사 쪽 숙소 ID는 소문자 공급사 ID로 시작하고 서비스 쪽 번호와 달라 보이며 되돌려진다`() {
        val catalog = SeedCatalog(single)

        val ids = (0 until 500).map { PropertyId("p%06d".format(it)) }
        val supplierIds = ids.map { catalog.toSupplier(s1, it)!! }
        assertThat(supplierIds).allMatch { it.matches(Regex("s1-h-\\d+")) }
        assertThat(supplierIds.toSet()).hasSize(ids.size)
        ids.forEach { assertThat(catalog.toService(s1, catalog.toSupplier(s1, it)!!)).isEqualTo(it) }
        val sequential = supplierIds.map { it.substringAfterLast('-').toLong() }.zipWithNext().count { (a, b) -> b == a + 1 }
        assertThat(sequential).isLessThan(5)
    }

    @Test
    fun `공급사마다 다른 방식으로 숙소 번호를 뒤섞는다`() {
        val catalog = SeedCatalog(double)
        val both = catalog.propertiesInRegion(catalog.regions()[0]).first { it.suppliers.size == 2 }.id

        val a = catalog.toSupplier(s1, both)!!.substringAfterLast('-')
        val b = catalog.toSupplier(s2, both)!!.substringAfterLast('-')
        assertThat(a).isNotEqualTo(b)
    }

    @Test
    fun `파는 공급사가 아니거나 모르는 ID는 null로 돌려준다`() {
        val catalog = SeedCatalog(single)
        val scrambled = catalog.toSupplier(s1, PropertyId("p000001"))!!.substringAfterLast('-')

        assertThat(catalog.toSupplier(s2, PropertyId("p000001"))).isNull()
        assertThat(catalog.toSupplier(s1, PropertyId("p999999"))).isNull()
        assertThat(catalog.toService(s1, "s1-h-abc")).isNull()
        assertThat(catalog.toService(s1, "s2-h-1")).isNull()
        assertThat(catalog.toService(s1, "s1-h-1000002")).isNull()
        assertThat(catalog.toService(s1, "s1-h-$scrambled".replace("-h-", "-h-00"))).isNull()
    }

    @Test
    fun `옵션 매핑은 객실 번호와 요금 번호를 담고 되돌려진다`() {
        val catalog = SeedCatalog(single)
        val option = catalog.rooms(PropertyId("p000123")).last().options.last()

        val ref = catalog.toSupplierOption(s1, option.optionId)!!
        assertThat(ref.roomId).matches("rm\\d{2}")
        assertThat(ref.rateId).matches("rt\\d{2}")
        assertThat(ref.propertyId).isEqualTo(catalog.toSupplier(s1, PropertyId("p000123")))
        assertThat(catalog.toServiceOption(s1, ref)).isEqualTo(option.roomTypeId to option.optionId)
    }

    @Test
    fun `없는 객실이나 요금을 가리키는 공급사 쪽 참조는 null이다`() {
        val catalog = SeedCatalog(single)
        val hotel = catalog.toSupplier(s1, PropertyId("p000123"))!!

        assertThat(catalog.toServiceOption(s1, SupplierOptionRef(hotel, "rm99", "rt01"))).isNull()
        assertThat(catalog.toServiceOption(s1, SupplierOptionRef(hotel, "rm01", "rt09"))).isNull()
        assertThat(catalog.toServiceOption(s1, SupplierOptionRef(hotel, "x", "y"))).isNull()
        assertThat(catalog.toSupplierOption(s1, OptionId("p000123-r99-o01"))).isNull()
    }

    @Test
    fun `설정이 범위를 벗어나면 만들 수 없다`() {
        assertThatThrownBy { SeedConfig(seed = 1, properties = 0) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { SeedConfig(seed = 1, properties = 10, regions = 11) }.isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { SeedConfig(seed = 1, suppliers = emptyList()) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
