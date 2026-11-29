package io.github.pkdgood.metasearchlayer.lab.audit

/** 관리용 API를 대신하는 스텁. 정답은 시각별로 값을 계단식으로 정해 둔다. */
class FakeGroundTruth(
    /** (옵션 ID) -> 시각순 (변경 시각, 금액 또는 null=품절) */
    private val optionHistory: Map<String, List<Pair<Long, Long?>>> = emptyMap(),
    /** (지역, 조합 키) -> 팔 수 있는 숙소 */
    private val bookable: Map<Pair<String, String>, Set<String>> = emptyMap(),
    private val checks: List<PriceCheckRecord> = emptyList(),
    private val changes: TruthChanges = TruthChanges(1, 0),
    /** 있으면 `bookable` 대신 시각별로 답한다 */
    private val bookableAt: ((String, String, Long) -> Set<String>)? = null,
) : GroundTruth {
    override fun option(
        supplierId: String, propertyId: String, roomTypeId: String, optionId: String,
        rateType: String, stayKey: String, atMs: Long,
    ): TruthOption {
        val value = optionHistory[optionId].orEmpty().lastOrNull { it.first <= atMs }?.second
        return TruthOption(value != null, value)
    }

    override fun bookable(regionId: String, stayKey: String, atMs: Long): Set<String> =
        bookableAt?.invoke(regionId, stayKey, atMs) ?: bookable[regionId to stayKey].orEmpty()

    override fun changes(supplierId: String, fromMs: Long, toMs: Long): TruthChanges = changes

    override fun priceChecks(supplierId: String, fromMs: Long, toMs: Long): List<PriceCheckRecord> =
        checks.filter { it.atMs in fromMs..toMs }
}
