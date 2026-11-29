package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.FixedWindowLimiter
import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.a.PriceCheckBook
import io.github.pkdgood.metasearchlayer.mocksupplier.dialect.b.BlockGate
import io.github.pkdgood.metasearchlayer.mocksupplier.engine.LatencySampler
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.SupplierProfile

/** 관리용 API로 바꾸는 값. 다음 요청부터 적용된다. */
data class Chaos(
    val latencyMultiplier: Double,
    val errorRate: Double,
    val limitPermits: Int,
    val changeRateMultiplier: Double,
    val outage: Boolean,
) {
    companion object {
        fun defaults(profile: SupplierProfile) = Chaos(1.0, profile.errorRate, profile.limit.permits, 1.0, false)
    }
}

/** 공급사 하나의 프로필과, 요청을 거치며 바뀌는 상태. */
class SupplierRuntime(val profile: SupplierProfile) {
    val latency = LatencySampler(profile.latency.p50Ms, profile.latency.p99Ms)
    val limiter = FixedWindowLimiter()
    val priceChecks = PriceCheckBook()
    val blockGate = BlockGate()

    @Volatile
    var chaos: Chaos = Chaos.defaults(profile)

    /** 한도, 차단, 가격 확인 장부, 혼란 값을 처음으로 되돌린다. */
    fun reset() {
        chaos = Chaos.defaults(profile)
        limiter.reset()
        blockGate.reset()
        priceChecks.reset()
    }
}

class SupplierRuntimes(profiles: List<SupplierProfile>) {
    private val byId = profiles.associate { it.id to SupplierRuntime(it) }

    operator fun get(sid: String): SupplierRuntime? = byId[sid]

    fun all(): Collection<SupplierRuntime> = byId.values
}
