package io.github.pkdgood.metasearchlayer.app.catalog

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status

class PropertyListCursorTest {
    private val idPattern = Regex("\"propertyId\":\"(p\\d+)\"")
    private val cursorPattern = Regex("\"nextCursor\":(null|\"([^\"]*)\")")

    private data class Page(val ids: List<String>, val nextCursor: String?)

    private fun ListFixture.page(cursor: String?): Page {
        val query = ListFixture.VALID_QUERY + (cursor?.let { "&cursor=$it" } ?: "")
        val body = list(query).andExpect(status().isOk).andReturn().response.contentAsString
        val next = cursorPattern.find(body)!!.groupValues[2].ifEmpty { null }
        return Page(idPattern.findAll(body).map { it.groupValues[1] }.toList(), next)
    }

    private fun sellable(count: Int): ListFixture {
        val f = ListFixture((0 until count).map { property(it) })
        (0 until count).forEach { f.store.put(pid(it), available(S1, option(pid(it), 100_000L + it))) }
        return f
    }

    @Test
    fun `A1 팔 수 있는 숙소가 50개면 20개, 20개, 10개와 null 커서로 끝난다`() {
        val f = sellable(50)

        val first = f.page(null)
        val second = f.page(first.nextCursor)
        val third = f.page(second.nextCursor)

        assertThat(first.ids).hasSize(20)
        assertThat(first.nextCursor).isNotNull()
        assertThat(second.ids).hasSize(20)
        assertThat(second.nextCursor).isNotNull()
        assertThat(third.ids).hasSize(10)
        assertThat(third.nextCursor).isNull()
        assertThat(second.ids.first()).isEqualTo("p000020")
        assertThat(third.ids.first()).isEqualTo("p000040")
    }

    @Test
    fun `A5 50페이지를 이어 조회하면 중복이 없고 끝이 아닌 응답은 모두 20개다`() {
        // 3개 중 1개만 값이 있어서 한 응답이 여러 청크를 훑는다. 60 단위 경계도 넘는다.
        val total = 3_300
        val f = ListFixture((0 until total).map { property(it) })
        (0 until total step 3).forEach { f.store.put(pid(it), available(S1, option(pid(it), 100_000L))) }

        val seen = mutableSetOf<String>()
        var cursor: String? = null
        var pages = 0
        do {
            val page = f.page(cursor)
            pages++
            assertThat(page.ids.filter { it in seen }).`as`("중복 없음").isEmpty()
            seen.addAll(page.ids)
            if (page.nextCursor != null) assertThat(page.ids).hasSize(20)
            cursor = page.nextCursor
        } while (cursor != null && pages < 60)

        assertThat(pages).isGreaterThanOrEqualTo(50)
        assertThat(seen).hasSize(1_100)
    }

    @Test
    fun `커서는 실은 마지막 숙소가 아니라 마지막으로 살펴본 숙소의 순위를 담는다`() {
        val f = ListFixture((0 until 100).map { property(it) })
        (0 until 100 step 2).forEach { f.store.put(pid(it), available(S1, option(pid(it), 100_000L))) }

        val first = f.page(null)

        assertThat(first.ids.last()).isEqualTo("p000038")
        assertThat(Cursor.decode(first.nextCursor!!)).isEqualTo(38)
        assertThat(f.page(first.nextCursor).ids.first()).isEqualTo("p000040")
    }

    @Test
    fun `20개를 채운 숙소가 지역의 마지막이면 커서는 null이다`() {
        val f = sellable(20)

        assertThat(f.page(null).nextCursor).isNull()
    }

    @Test
    fun `마지막 숙소들이 팔 수 없어도 끝에 닿으면 커서는 null이다`() {
        val f = ListFixture((0 until 30).map { property(it) })
        (0 until 10).forEach { f.store.put(pid(it), available(S1, option(pid(it), 100_000L))) }

        val page = f.page(null)

        assertThat(page.ids).hasSize(10)
        assertThat(page.nextCursor).isNull()
    }

    @Test
    fun `A8 깨진 커서는 400 BAD_CURSOR다`() {
        val f = sellable(30)

        for (bad in listOf("!!!", "bm90LWEtbnVtYmVy", "LTU", "x")) {
            f.list("${ListFixture.VALID_QUERY}&cursor=$bad")
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error").value("BAD_CURSOR"))
        }
    }

    @Test
    fun `끝을 지난 커서는 빈 items와 null 커서다`() {
        val f = sellable(30)

        val page = f.page(Cursor.encode(29))

        assertThat(page.ids).isEmpty()
        assertThat(page.nextCursor).isNull()
    }

    @Test
    fun `커서 값은 순위 정수를 그대로 드러내지 않는다`() {
        assertThat(Cursor.encode(237)).isEqualTo("MjM3")
        assertThat(Cursor.decode("MjM3")).isEqualTo(237)
    }
}
