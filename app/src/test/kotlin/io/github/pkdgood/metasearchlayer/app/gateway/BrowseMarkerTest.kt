package io.github.pkdgood.metasearchlayer.app.gateway

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture

class BrowseMarkerTest {
    @Test
    fun `표시 밖에서는 current가 null이다`() {
        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `during 안에서는 endpoint 이름이 보이고 끝나면 사라진다`() {
        val inside = BrowseMarker.during("list") { BrowseMarker.current() }

        assertThat(inside).isEqualTo("list")
        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `during은 block의 반환값을 그대로 돌려준다`() {
        assertThat(BrowseMarker.during("list") { 42 }).isEqualTo(42)
    }

    @Test
    fun `block이 예외를 던져도 표시가 남지 않는다`() {
        assertThatThrownBy { BrowseMarker.during("list") { error("boom") } }
            .isInstanceOf(IllegalStateException::class.java)

        assertThat(BrowseMarker.current()).isNull()
    }

    @Test
    fun `겹쳐 쓰면 안쪽이 끝난 뒤 바깥 표시로 돌아간다`() {
        val observed = BrowseMarker.during("outer") {
            val inner = BrowseMarker.during("inner") { BrowseMarker.current() }
            inner to BrowseMarker.current()
        }

        assertThat(observed).isEqualTo("inner" to "outer")
    }

    @Test
    fun `표시는 다른 스레드에 보이지 않는다`() {
        val onOtherThread = BrowseMarker.during("list") {
            CompletableFuture.supplyAsync { BrowseMarker.current() }.get()
        }

        assertThat(onOtherThread).isNull()
    }
}
