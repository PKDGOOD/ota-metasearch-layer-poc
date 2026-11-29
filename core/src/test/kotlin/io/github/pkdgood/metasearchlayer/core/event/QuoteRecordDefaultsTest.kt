package io.github.pkdgood.metasearchlayer.core.event

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class QuoteRecordDefaultsTest {
    @Test
    fun `1단계처럼 새 필드 없이 만든 QuoteRecord는 screenId와 checkedAtMs가 null이다`() {
        val record = QuoteRecord(
            requestId = "r1", atMs = 1, clientId = "c", supplierId = "S1", propertyId = "p000001",
            roomTypeId = "rm01", optionId = "o1", rateType = "REFUNDABLE", stayKey = "k",
            displayedTotalMinor = 100, result = "MATCH", reason = null, totalMinor = 100, validUntilMs = null,
        )

        assertThat(record.screenId).isNull()
        assertThat(record.checkedAtMs).isNull()
    }
}
