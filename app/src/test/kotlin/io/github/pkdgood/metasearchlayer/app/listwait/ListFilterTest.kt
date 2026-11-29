package io.github.pkdgood.metasearchlayer.app.listwait

import io.github.pkdgood.metasearchlayer.core.model.SubRegionId
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class ListFilterTest {
    @Test
    fun `값을 하나도 주지 않은 필터는 비어 있다`() {
        assertThat(ListFilter.NONE.isEmpty).isTrue()
    }

    @Test
    fun `항목 하나라도 있으면 비어 있지 않다`() {
        assertThat(ListFilter(stars = setOf(5)).isEmpty).isFalse()
        assertThat(ListFilter(minReview = 4.0).isEmpty).isFalse()
        assertThat(ListFilter(subRegions = setOf(SubRegionId("rg001-s01"))).isEmpty).isFalse()
    }
}
