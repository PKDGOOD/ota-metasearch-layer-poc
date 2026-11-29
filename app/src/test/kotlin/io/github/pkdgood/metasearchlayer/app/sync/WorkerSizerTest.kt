package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.app.gateway.GatewayResult
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.junit.jupiter.api.Test
import java.time.Duration

/** 워커 수 자동(07 문서 11절, Y45 ~ Y47). */
class WorkerSizerTest {
    private val sid = SupplierId("S1")
    private val meters = SimpleMeterRegistry()

    private fun sizer(props: SyncProperties = SyncProperties(), ratePerSec: Double = 9.83) =
        WorkerSizer(props, { ratePerSec }, meters)

    @Test
    fun `Y45 초당 9_83에 호출 시간 0_58초면 워커 12개다`() {
        val sizer = sizer()
        sizer.record(sid, 580.0)

        assertThat(sizer.compute(sid)).isEqualTo(12)
    }

    @Test
    fun `Y46 잰 것이 없으면 initial-latency로 구해 20개다`() {
        assertThat(sizer().compute(sid)).isEqualTo(20)
    }

    @Test
    fun `Y46 workers를 5로 고정하면 호출 시간과 상관없이 5개다`() {
        val sizer = sizer(SyncProperties(workers = 5))
        sizer.record(sid, 3000.0)

        assertThat(sizer.compute(sid)).isEqualTo(5)
        assertThat(sizer.loopCount).isEqualTo(5)
    }

    @Test
    fun `Y46 계산값이 workers-max를 넘으면 workers-max다`() {
        val sizer = sizer(SyncProperties(workersMax = 8))

        assertThat(sizer.compute(sid)).isEqualTo(8)
        assertThat(sizer.loopCount).isEqualTo(8)
    }

    @Test
    fun `계산값이 1보다 작아도 워커는 하나 이상이다`() {
        val sizer = sizer(ratePerSec = 0.0)

        assertThat(sizer.compute(sid)).isEqualTo(1)
    }

    @Test
    fun `호출 시간의 지수 이동 평균은 새 값에 0_2를 준다`() {
        val sizer = sizer()
        sizer.record(sid, 1000.0)
        sizer.record(sid, 500.0)

        assertThat(sizer.latencyMs(sid)).isCloseTo(900.0, Offset.offset(1e-9))
    }

    @Test
    fun `Y47 NoBudget만 받으면 호출 시간이 바뀌지 않는다`() {
        val sizer = sizer()
        val gateway = FakeGateway().apply { respond = { GatewayResult.NoBudget } }
        val fetcher = CellFetcher(gateway, FakePublisher(), meters, Duration.ofSeconds(5), sizer)

        fetcher.fetch(sid, STAY, listOf(PropertyId("p1")))

        assertThat(sizer.latencyMs(sid)).isEqualTo(1000.0)
    }

    @Test
    fun `Ok, Throttled, Failed는 호출 시간에 들어간다`() {
        val results = listOf<GatewayResult<List<io.github.pkdgood.metasearchlayer.core.model.Observation>>>(
            GatewayResult.Ok(emptyList()),
            GatewayResult.Throttled(null),
            GatewayResult.Failed(io.github.pkdgood.metasearchlayer.core.supplier.FailureKind.TIMEOUT, "느림"),
        )
        for (result in results) {
            val sizer = sizer()
            val gateway = FakeGateway().apply { respond = { _ -> Thread.sleep(30); result } }
            val fetcher = CellFetcher(gateway, FakePublisher(), meters, Duration.ofSeconds(5), sizer)

            fetcher.fetch(sid, STAY, listOf(PropertyId("p1")))

            assertThat(sizer.latencyMs(sid)).`as`(result.toString()).isBetween(25.0, 900.0)
        }
    }

    @Test
    fun `refresh는 구한 값을 반영하고 지표 sync_workers에 올린다`() {
        val sizer = sizer()
        assertThat(sizer.refresh(sid)).isEqualTo(20)
        assertThat(meters.get("metasearchlayer_sync_workers").tag("sid", sid.value).gauge().value()).isEqualTo(20.0)

        sizer.record(sid, 580.0)
        sizer.refresh(sid)

        assertThat(sizer.current(sid)).isEqualTo(12)
        assertThat(meters.get("metasearchlayer_sync_workers").tag("sid", sid.value).gauge().value()).isEqualTo(12.0)
    }

    @Test
    fun `workers를 고정하면 지표도 그 값이다`() {
        val sizer = sizer(SyncProperties(workers = 3))

        sizer.refresh(sid)

        assertThat(meters.get("metasearchlayer_sync_workers").tag("sid", sid.value).gauge().value()).isEqualTo(3.0)
    }
}
