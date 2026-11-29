package io.github.pkdgood.metasearchlayer.app.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

/** 리스트 필터(06 문서 1.1)의 A9 ~ A17. */
class PropertyListFilterTest {
    private val base = ListFixture.VALID_QUERY

    /**
     * 순위 i의 숙소: 별은 3 + i % 3, 평점은 [3.9, 4.0, 4.5][i % 3], 하위 지역은 s0(1 + i / 3 % 3).
     * 전부 팔 수 있다.
     */
    private fun fixture(count: Int = 60, listSampleRate: Double = 0.0, coverageSampleRate: Double = 0.0): ListFixture {
        val properties = (0 until count).map {
            property(
                it,
                stars = 3 + it % 3,
                review = listOf(3.9, 4.0, 4.5)[it % 3],
                subRegion = "rg001-s0${1 + it / 3 % 3}",
            )
        }
        return ListFixture(properties, listSampleRate, coverageSampleRate).also { f ->
            properties.forEach { f.store.put(it.id, available(S1, option(it.id, 100_000L + it.rank))) }
        }
    }

    private fun ids(f: ListFixture, query: String): List<String> {
        val body = f.list(query).andExpect(status().isOk).andReturn().response.contentAsString
        return Regex("\"propertyId\":\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList()
    }

    @Test
    fun `A9 stars=4,5면 4성과 5성만 싣고 끝이 아니면 20개다`() {
        val f = fixture()

        f.list("$base&stars=4,5")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(20))
            .andExpect(jsonPath("$.items[?(@.starRating == 3)]").isEmpty)
            .andExpect(jsonPath("$.nextCursor").isNotEmpty)
    }

    @Test
    fun `stars의 중복은 무시한다`() {
        val f = fixture()

        assertThat(ids(f, "$base&stars=5,5,5")).isEqualTo(ids(f, "$base&stars=5"))
    }

    @Test
    fun `A10 minReview=4_0이면 4_0 이상만 싣고 4_0인 숙소도 싣는다`() {
        val f = fixture(count = 9)

        val listed = ids(f, "$base&minReview=4.0")

        assertThat(listed).containsExactly("p000001", "p000002", "p000004", "p000005", "p000007", "p000008")
    }

    @Test
    fun `A11 subRegion에 하위 지역 둘을 주면 그 둘의 숙소만 싣는다`() {
        val f = fixture(count = 27)

        val listed = ids(f, "$base&subRegion=rg001-s01,rg001-s03")

        val expected = (0 until 27).filter { it / 3 % 3 != 1 }.map { pid(it).value }.take(20)
        assertThat(listed).isEqualTo(expected)
    }

    @Test
    fun `A12 필터 셋을 함께 주면 셋을 모두 만족하는 숙소만 싣는다`() {
        val f = fixture(count = 27)

        val listed = ids(f, "$base&stars=5&minReview=4.5&subRegion=rg001-s02")

        assertThat(listed).containsExactly("p000005", "p000014", "p000023")
    }

    @Test
    fun `A13 필터에 맞고 팔 수 있는 숙소가 15개뿐이면 15개와 null 커서다`() {
        val f = fixture(count = 45)

        f.list("$base&stars=5")
            .andExpect(jsonPath("$.items.length()").value(15))
            .andExpect(jsonPath("$.nextCursor").value(null as String?))
    }

    @Test
    fun `A14 필터를 준 채 50페이지를 연속 조회하면 중복이 없고 끝이 아닌 응답은 20개다`() {
        val f = fixture(count = 1500)
        val seen = mutableListOf<String>()
        var cursor: String? = null
        var pages = 0

        do {
            val query = "$base&stars=4,5" + (cursor?.let { "&cursor=$it" } ?: "")
            val body = f.list(query).andExpect(status().isOk).andReturn().response.contentAsString
            val page = Regex("\"propertyId\":\"([^\"]*)\"").findAll(body).map { it.groupValues[1] }.toList()
            cursor = Regex("\"nextCursor\":\"([^\"]*)\"").find(body)?.groupValues?.get(1)
            if (cursor != null) assertThat(page).hasSize(20)
            seen += page
            pages++
        } while (cursor != null && pages < 50)

        assertThat(pages).isEqualTo(50)
        assertThat(seen).hasSize(1000).doesNotHaveDuplicates()
    }

    @Test
    fun `A15 필터에 걸러진 숙소는 저장소에서 읽지 않고 scanned에 세지 않는다`() {
        val f = fixture(count = 30)

        f.list("$base&stars=5").andExpect(status().isOk)

        val fiveStar = (0 until 30).filter { it % 3 == 2 }.map { pid(it) }
        assertThat(f.store.readIds).containsExactlyElementsOf(fiveStar)
        assertThat(f.meters.find("metasearchlayer.list.scanned").summary()!!.max()).isEqualTo(10.0)
    }

    @Test
    fun `A16 범위 밖 stars와 minReview, 다른 지역의 하위 지역은 400 BAD_REQUEST다`() {
        val f = fixture(count = 9)

        for (
        bad in listOf(
            "stars=6", "stars=0", "stars=x", "stars=4,", "minReview=5.5", "minReview=-0.1", "minReview=abc",
            "subRegion=rg002-s01", "subRegion=rg001-s09", "subRegion=rg001-s01,rg002-s01",
        )
        ) {
            f.list("$base&$bad")
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error").value("BAD_REQUEST"))
        }
    }

    @Test
    fun `필터를 바꾼 요청에 옛 커서를 주면 그 순위 다음부터 새 필터로 이어 간다`() {
        val f = fixture(count = 30)

        val listed = ids(f, "$base&stars=5&cursor=${Cursor.encode(10)}")

        assertThat(listed).first().isEqualTo("p000011")
    }

    @Test
    fun `A17 필터가 걸린 첫 페이지는 ListSample을 남기지 않고 CoverageSnapshot은 남긴다`() {
        val f = fixture(count = 9, listSampleRate = 1.0, coverageSampleRate = 1.0)

        f.list("$base&stars=5", "X-Request-Id" to "filtered")
        f.list(base, "X-Request-Id" to "plain")

        assertThat(f.recorder.listSamples.map { it.requestId }).containsExactly("plain")
        assertThat(f.recorder.coverageSnapshots.map { it.requestId }).containsExactlyInAnyOrder("filtered", "plain")
        assertThat(f.recorder.coverageSnapshots.first { it.requestId == "filtered" }.listablePropertyIds).hasSize(9)
    }
}
