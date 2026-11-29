package io.github.pkdgood.metasearchlayer.lab.audit

import io.github.pkdgood.metasearchlayer.core.event.QuoteRecord

/** 결제 확인 기록의 사후 대조(I4). `MATCH`와 `CHANGED`가 공급사가 실제로 내준 금액인지 본다. */
object QuoteAudit {
    data class Result(val checked: Int, val unbacked: List<QuoteRecord>)

    /**
     * 확정 결과(`MATCH`, `CHANGED`) 기록마다, 같은 대상과 같은 금액으로 그 요청 시각 직전
     * (`checkoutTimeoutMs` 이내)에 공급사가 내준 가격 확인 기록이 있는지 본다.
     * 정답 가격과 직접 비교하지 않는다. 공급사는 가격 확인 응답을 유효 시간 동안 고정하기 때문이다.
     */
    fun verify(quotes: List<QuoteRecord>, truth: GroundTruth, checkoutTimeoutMs: Long): Result {
        val confirmed = quotes.filter { it.result == "MATCH" || it.result == "CHANGED" }
        val unbacked = mutableListOf<QuoteRecord>()
        confirmed.groupBy { it.supplierId }.forEach { (sid, records) ->
            val from = records.minOf { it.atMs } - checkoutTimeoutMs
            val to = records.maxOf { it.atMs }
            val issued = truth.priceChecks(sid, from, to)
                .filter { it.available && it.total != null }
                .groupBy { Key(it.propertyId, it.optionId, it.rateType, it.stayKey, it.total!!) }
            records.forEach { q ->
                val amount = q.totalMinor ?: q.displayedTotalMinor
                val candidates = issued[Key(q.propertyId, q.optionId, q.rateType, q.stayKey, amount)].orEmpty()
                if (candidates.none { it.atMs in (q.atMs - checkoutTimeoutMs)..q.atMs }) unbacked += q
            }
        }
        return Result(confirmed.size, unbacked)
    }

    /** 정답과 직접 대조하는 공급사(가격 확인을 고정하지 않는 방언 B)의 I4 집계 */
    data class DirectResult(val checked: Int, val violations: Int, val matchedAtWindowEnd: Int, val unverifiable: Int)

    /**
     * 가격 확인 결과를 고정하지 않는 공급사의 `MATCH`, `CHANGED` 기록을 확인 시각(`checkedAtMs`)의 정답과 직접 비교한다(08 문서 6.4).
     * 다르면 응답 시각(`atMs`)의 정답과 한 번 더 비교해 같으면 `matchedAtWindowEnd`로 센다. 둘 다 다르면 위반.
     * `checkedAtMs`가 null이면 판정할 수 없다(`unverifiable`).
     */
    fun verifyDirect(quotes: List<QuoteRecord>, truth: GroundTruth): DirectResult {
        var checked = 0
        var violations = 0
        var atEnd = 0
        var unverifiable = 0
        quotes.filter { it.result == "MATCH" || it.result == "CHANGED" }.forEach { q ->
            checked++
            val checkedAt = q.checkedAtMs
            if (checkedAt == null) {
                unverifiable++
                return@forEach
            }
            val amount = q.totalMinor ?: q.displayedTotalMinor
            fun same(at: Long) = IdealLine.truthAt(truth, q, at).let { it.available && it.total == amount }
            when {
                same(checkedAt) -> Unit
                same(q.atMs) -> atEnd++
                else -> violations++
            }
        }
        return DirectResult(checked, violations, atEnd, unverifiable)
    }

    fun directVerdict(results: Map<String, DirectResult>): Verdict {
        val detail = results.entries.joinToString("; ") { (sid, r) ->
            "$sid 확인 ${r.checked}건, 위반 ${r.violations}건, 응답 시각의 정답과 일치 ${r.matchedAtWindowEnd}건, 판정 불가 ${r.unverifiable}건"
        }
        val pass = when {
            results.values.any { it.violations > 0 } -> false
            results.values.any { it.unverifiable > 0 } -> null
            else -> true
        }
        return Verdict(pass, detail)
    }

    fun verdict(result: Result): Verdict {
        val ok = result.unbacked.isEmpty()
        return Verdict(ok, "확인한 결제 ${result.checked}건 중 공급사 기록이 없는 것 ${result.unbacked.size}건")
    }

    private data class Key(val propertyId: String, val optionId: String, val rateType: String, val stayKey: String, val total: Long)
}
