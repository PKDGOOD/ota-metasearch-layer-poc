package io.github.pkdgood.metasearchlayer.app.checkout

import io.github.pkdgood.metasearchlayer.core.model.OptionId
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.RoomTypeId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** 결제 확인(06 문서 2절). 컨트롤러가 이 인터페이스만 안다. */
interface QuoteService {
    /** 대상 숙소나 공급사를 모르면 [QuoteTargetNotFound]. */
    fun quote(input: QuoteInput, context: RequestContext): QuoteOutcome
}

data class QuoteInput(
    val supplierId: SupplierId,
    val propertyId: PropertyId,
    val roomTypeId: RoomTypeId,
    val optionId: OptionId,
    val rateType: RateType,
    val stay: StayQuery,
    val displayedTotalMinor: Long,
)

/** X-Request-Id, X-Client-Id, X-Debug-Screen 헤더에서 온 값(08 문서 1, 1.1절). screenId는 실험에서만 붙는다. */
data class RequestContext(val requestId: String, val clientId: String, val screenId: String? = null)

sealed interface QuoteOutcome {
    data class Verified(val response: QuoteResponse) : QuoteOutcome

    data class Unverified(val reason: String, val retryAfterMs: Long) : QuoteOutcome
}

class QuoteTargetNotFound(message: String) : RuntimeException(message)
