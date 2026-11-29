package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.catalog.pid
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

class DetailSampleTest {
    private val fixture = DetailApiFixture()
    private val p = pid(1)

    private fun seed() = fixture.store.put(
        p,
        stay(SUPPLIER_S1, "A" to rate(opt(p, 1, 1, "A", 150_000), opt(p, 1, 2, "A", 130_000))),
        stay(SUPPLIER_S2, "A" to rate(state = io.github.pkdgood.metasearchlayer.core.model.StockState.SOLD_OUT)),
    )

    @Test
    fun `X-Debug-Screen이 있으면 응답과 같은 순서의 공급사로 DetailSample을 남긴다`() {
        seed()

        fixture.detail(headers = arrayOf("X-Debug-Screen" to "screen-1", "X-Client-Id" to "c-1", "X-Request-Id" to "r-1"))
            .andExpect(status().isOk)

        val sample = fixture.audit.samples.single()
        assertThat(sample.requestId).isEqualTo("r-1")
        assertThat(sample.screenId).isEqualTo("screen-1")
        assertThat(sample.clientId).isEqualTo("c-1")
        assertThat(sample.atMs).isEqualTo(fixture.clock.millis())
        assertThat(sample.regionId).isEqualTo("rg001")
        assertThat(sample.propertyId).isEqualTo("p000001")
        assertThat(sample.stayKey).isEqualTo(DetailApiFixture.STAY.key)
        assertThat(sample.listed).isNull()
        assertThat(sample.suppliers.map { it.supplierId }).containsExactly("S1", "S2")
        val s1 = sample.suppliers[0]
        assertThat(s1.cheapestOptionId).isEqualTo("p000001-r01-o02")
        assertThat(s1.cheapestRateType).isEqualTo("A")
        assertThat(s1.cheapestTotalMinor).isEqualTo(130_000)
        assertThat(s1.refetch).isEqualTo("NOT_NEEDED")
        assertThat(s1.confirmedAtMs).isEqualTo(NOW.toEpochMilli())
        val s2 = sample.suppliers[1]
        assertThat(s2.available).isFalse()
        assertThat(s2.cheapestOptionId).isNull()
        assertThat(s2.cheapestTotalMinor).isNull()
    }

    @Test
    fun `헤더가 없으면 기록을 남기지 않는다`() {
        seed()

        fixture.detail().andExpect(status().isOk)

        assertThat(fixture.audit.samples).isEmpty()
    }

    @Test
    fun `X-Debug-Listed가 있으면 경과 시간을 뺀 listedAtMs와 함께 담는다`() {
        seed()

        fixture.detail(headers = arrayOf("X-Debug-Screen" to "s", "X-Debug-Listed" to "S1|150000|1795889123456|2500"))
            .andExpect(status().isOk)

        val listed = fixture.audit.samples.single().listed!!
        assertThat(listed.supplierId).isEqualTo("S1")
        assertThat(listed.totalMinor).isEqualTo(150_000)
        assertThat(listed.confirmedAtMs).isEqualTo(1_795_889_123_456)
        assertThat(listed.listedAtMs).isEqualTo(fixture.clock.millis() - 2500)
    }

    @Test
    fun `X-Debug-Listed가 형식에 맞지 않으면 listed는 null이고 요청은 성공한다`() {
        seed()
        val malformed = listOf("garbage", "S1|x|1|2", "S1|1|2", "S1|1|2|-5", "|1|2|3", "S1|1|2|3|4")

        for (value in malformed) {
            fixture.detail(headers = arrayOf("X-Debug-Screen" to "s", "X-Debug-Listed" to value)).andExpect(status().isOk)
        }

        assertThat(fixture.audit.samples).hasSize(malformed.size)
        assertThat(fixture.audit.samples.map { it.listed }).containsOnlyNulls()
    }

    @Test
    fun `기록이 실패해도 응답은 200이다`() {
        seed()
        fixture.audit.failure = IllegalStateException("kafka down")

        fixture.detail(headers = arrayOf("X-Debug-Screen" to "s")).andExpect(status().isOk)
    }

    @Test
    fun `화면 ID가 64자를 넘으면 기록하지 않고 응답은 200이다`() {
        seed()

        fixture.detail(headers = arrayOf("X-Debug-Screen" to "x".repeat(65))).andExpect(status().isOk)

        assertThat(fixture.audit.samples).isEmpty()
    }
}
