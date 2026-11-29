package io.github.pkdgood.metasearchlayer.app.budget

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.core.model.BudgetClass
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.AdapterResult
import io.github.pkdgood.metasearchlayer.core.supplier.Capabilities
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheck
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckRequest
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.github.pkdgood.metasearchlayer.core.supplier.RateRequest
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.assertj.core.api.Assertions.within
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
import java.time.Duration

class BudgetParamsTest {
    private val s1 = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = true)
    private val s2 = LimitSpec.Rate(permits = 10, per = Duration.ofSeconds(1), windowAligned = true)

    private fun capsOf(params: BudgetParams) = params.caps().let { listOf(it.checkout, it.detail, it.listWait, it.background) }

    @Test
    fun `P1 S1 한도는 burst 10, ratePerSec 9_83이고 칸은 2, 2, 2, 4이다`() {
        val params = BudgetParams.from(s1, checkoutFloor = 2, rateTypes = 2)

        assertThat(params.burst()).isEqualTo(10)
        assertThat(params.ratePerSec()).isCloseTo(9.83, within(0.01))
        assertThat(capsOf(params)).containsExactly(2.0, 2.0, 2.0, 4.0)
        assertThat(params.alignedWindowMs).isEqualTo(60_000L)
    }

    @Test
    fun `P2 S2 한도는 burst 3, ratePerSec 7이고 checkoutFloor 2면 칸이 2, 0, 0, 1이고 1이면 1, 1, 0, 1이다`() {
        val floor2 = BudgetParams.from(s2, checkoutFloor = 2)
        val floor1 = BudgetParams.from(s2, checkoutFloor = 1)

        assertThat(floor2.burst()).isEqualTo(3)
        assertThat(floor2.ratePerSec()).isEqualTo(7.0)
        assertThat(capsOf(floor2)).containsExactly(2.0, 0.0, 0.0, 1.0)
        assertThat(capsOf(floor1)).containsExactly(1.0, 1.0, 0.0, 1.0)
    }

    @Test
    fun `P3 permits 5, per 500ms, windowAligned는 burst 2, ratePerSec 6이다`() {
        val params = BudgetParams.from(LimitSpec.Rate(5, Duration.ofMillis(500), windowAligned = true), checkoutFloor = 2)

        assertThat(params.burst()).isEqualTo(2)
        assertThat(params.ratePerSec()).isEqualTo(6.0)
    }

    @Test
    fun `windowAligned가 아니면 permits를 per초로 나눈 값이 ratePerSec이고 burst는 permits를 넘지 않는다`() {
        val slow = BudgetParams.from(LimitSpec.Rate(30, Duration.ofSeconds(60), windowAligned = false), checkoutFloor = 0)
        val s1Plain = BudgetParams.from(LimitSpec.Rate(600, Duration.ofSeconds(60), windowAligned = false), checkoutFloor = 2)

        assertThat(slow.burst()).isEqualTo(1)
        assertThat(slow.ratePerSec()).isEqualTo(0.5)
        assertThat(s1Plain.burst()).isEqualTo(10)
        assertThat(s1Plain.ratePerSec()).isEqualTo(10.0)
    }

    @Test
    fun `실효 한도를 낮추면 그 값으로 burst와 ratePerSec이 다시 계산된다`() {
        val params = BudgetParams.from(s1, checkoutFloor = 2)

        assertThat(params.burst(300)).isEqualTo(5)
        assertThat(params.ratePerSec(300)).isCloseTo(4.9167, within(0.001))
    }

    @Test
    fun `checkoutFloor가 burst 이상이어도 거부하지 않고 CHECKOUT 칸을 burst 빼기 1로 줄인다`() {
        val params = BudgetParams.from(s2, checkoutFloor = 5)

        assertThat(capsOf(params)).containsExactly(2.0, 0.0, 0.0, 1.0)
    }

    @Test
    fun `P4 windowAligned에 permits 1이면 거부한다`() {
        assertThatThrownBy { BudgetParams.from(LimitSpec.Rate(1, Duration.ofSeconds(1), windowAligned = true), checkoutFloor = 2) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `P5 detailShare와 listWaitShare의 합이 1 이상이거나 음수면 거부한다`() {
        assertThatThrownBy { BudgetParams.from(s1, 2, detailShare = 0.6, listWaitShare = 0.4) }
            .isInstanceOf(IllegalArgumentException::class.java)
        assertThatThrownBy { BudgetParams.from(s1, 2, detailShare = -0.1, listWaitShare = 0.05) }
            .isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `P6 몫이 0보다 큰데 칸이 0인 등급이 있으면 기동 때 경고 로그를 한 줄 남긴다`() {
        val adapter = object : SupplierAdapter {
            override val supplierId = SupplierId("S2")
            override val capabilities = Capabilities(
                batchSize = 5,
                rateTypes = listOf(RateType("RO")),
                limit = s2,
                priceCheck = PriceCheckSupport.ViaRates,
                providesVersion = true,
            )

            override fun fetchRates(request: RateRequest): AdapterResult<List<io.github.pkdgood.metasearchlayer.core.model.Observation>> =
                error("unused")

            override fun priceCheck(request: PriceCheckRequest): AdapterResult<PriceCheck> = error("unused")
        }
        val registry = object : AdapterRegistry {
            override fun adapter(supplierId: SupplierId): SupplierAdapter = adapter

            override fun supplierIds(): List<SupplierId> = listOf(adapter.supplierId)
        }
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        val logger = LoggerFactory.getLogger(BudgetStartupCheck::class.java) as Logger
        logger.addAppender(appender)

        try {
            BudgetStartupCheck(registry, BudgetParamsResolver(registry, BudgetProperties())).afterSingletonsInstantiated()
        } finally {
            logger.detachAppender(appender)
        }

        val warnings = appender.list.filter { it.level.toString() == "WARN" }
        assertThat(warnings).hasSize(1)
        assertThat(warnings[0].formattedMessage).contains("sid=S2").contains(BudgetClass.DETAIL.name).contains(BudgetClass.LIST_WAIT.name)
    }
}
