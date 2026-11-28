package io.github.pkdgood.metasearchlayer.core.supplier

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.RateType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant

class AdapterContractTypesTest {
    /** 게이트웨이가 하는 것처럼 결과의 모든 경우를 when으로 빠짐없이 나눈다. 경우가 늘면 컴파일이 깨진다. */
    private fun describe(result: AdapterResult<List<Observation>>): String = when (result) {
        is AdapterResult.Ok -> "ok:${result.value.size}"
        is AdapterResult.Throttled -> "throttled:${result.retryAfter}"
        is AdapterResult.Blocked -> "blocked:${result.until}"
        is AdapterResult.Failed -> "failed:${result.kind}"
    }

    @Test
    fun `값이 없는 실패 결과는 어떤 결과 타입 자리에도 들어간다`() {
        val results: List<AdapterResult<List<Observation>>> = listOf(
            AdapterResult.Ok(emptyList()),
            AdapterResult.Throttled(null),
            AdapterResult.Blocked(Instant.ofEpochSecond(10)),
            AdapterResult.Failed(FailureKind.TIMEOUT, "slow"),
        )

        assertThat(results.map(::describe))
            .containsExactly("ok:0", "throttled:null", "blocked:1970-01-01T00:00:10Z", "failed:TIMEOUT")
    }

    @Test
    fun `같은 값의 결과는 같다`() {
        assertThat(AdapterResult.Throttled(Duration.ofSeconds(1))).isEqualTo(AdapterResult.Throttled(Duration.ofSeconds(1)))
        assertThat(AdapterResult.Failed(FailureKind.AUTH, "x")).isNotEqualTo(AdapterResult.Failed(FailureKind.MALFORMED, "x"))
    }

    @Test
    fun `능력 선언은 프로필 값을 그대로 담는 값 타입이다`() {
        val fromProfile = Capabilities(
            batchSize = 250,
            rateTypes = listOf(RateType("A"), RateType("B")),
            limit = LimitSpec.Rate(permits = 600, per = Duration.ofSeconds(60), windowAligned = true),
            priceCheck = PriceCheckSupport.Dedicated(Duration.ofSeconds(60)),
            providesVersion = true,
        )

        assertThat(fromProfile.copy()).isEqualTo(fromProfile)
        assertThat(fromProfile.copy(priceCheck = PriceCheckSupport.ViaRates)).isNotEqualTo(fromProfile)
    }

    @Test
    fun `한도 종류와 가격 확인 방식은 빠짐없이 나눌 수 있다`() {
        val limits: List<LimitSpec> = listOf(LimitSpec.Rate(600, Duration.ofSeconds(60), false), LimitSpec.Concurrency(8))
        val checks: List<PriceCheckSupport> = listOf(PriceCheckSupport.Dedicated(Duration.ofSeconds(60)), PriceCheckSupport.ViaRates)

        val limitKinds = limits.map { when (it) { is LimitSpec.Rate -> "rate"; is LimitSpec.Concurrency -> "concurrency" } }
        val checkKinds = checks.map { when (it) { is PriceCheckSupport.Dedicated -> "dedicated"; PriceCheckSupport.ViaRates -> "via-rates" } }

        assertThat(limitKinds).containsExactly("rate", "concurrency")
        assertThat(checkKinds).containsExactly("dedicated", "via-rates")
    }
}
