package io.github.pkdgood.metasearchlayer.core.policy

/** `uniform`: 모든 대상이 같은 빈도 `R ÷ N`(07 문서 9절). */
internal object UniformPolicy : CappedPolicy() {
    override val name = "uniform"

    override fun eligible(target: PolicyTarget) = true

    override fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray =
        DoubleArray(active.size) { budget / active.size }
}

/** `change-proportional`: 변경이 잦은 대상에 더 자주. `R × Δ_i ÷ ΣΔ`. */
internal object ChangeProportionalPolicy : CappedPolicy() {
    override val name = "change-proportional"

    override fun eligible(target: PolicyTarget) = true

    override fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray {
        val total = active.sumOf { targets[it].changeRate }
        if (total <= 0.0) return DoubleArray(active.size) { budget / active.size }
        return DoubleArray(active.size) { budget * targets[active[it]].changeRate / total }
    }
}

/** `demand-only`: 수요에 비례. μ = 0인 대상은 0. `R × μ_i ÷ Σμ`. */
internal object DemandOnlyPolicy : DemandBasedPolicy() {
    override val name = "demand-only"

    override fun allocate(targets: List<PolicyTarget>, active: List<Int>, budget: Double): DoubleArray {
        val total = active.sumOf { targets[it].demand.coerceAtLeast(0.0) }
        return DoubleArray(active.size) { budget * targets[active[it]].demand.coerceAtLeast(0.0) / total }
    }
}

/** 설정 이름에서 정책을 고른다(07 문서 5절, 9절). */
object SyncPolicies {
    private val all: List<SyncPolicy> = listOf(UniformPolicy, ChangeProportionalPolicy, DemandOnlyPolicy, BinaryOptimalPolicy, HarmonicOptimalPolicy)

    val names: List<String> get() = all.map { it.name }

    /** 이름이 없으면 [IllegalArgumentException]. 설정 검증이 기동을 실패시키는 데 쓴다(Y39). */
    fun byName(name: String): SyncPolicy =
        all.firstOrNull { it.name == name }
            ?: throw IllegalArgumentException("알 수 없는 수집 정책: $name (가능한 값: ${names.joinToString()})")
}
