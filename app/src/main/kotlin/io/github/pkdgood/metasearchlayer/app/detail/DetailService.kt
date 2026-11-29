package io.github.pkdgood.metasearchlayer.app.detail

import io.github.pkdgood.metasearchlayer.app.store.SupplierStay
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.PropertyInfo
import io.github.pkdgood.metasearchlayer.core.model.StayQuery

/** 상세 API와 결제 확인(06 문서 2.1)이 쓴다(09 문서, 2단계). 구현은 WP DETAIL이 넣는다. */
interface DetailService {
    /** 상세(06 문서 4절). 판단과 상한을 거쳐 필요한 공급사만 다시 묻는다. 등급 DETAIL. */
    fun detail(propertyId: PropertyId, stay: StayQuery, clientId: String): DetailView

    /** 결제 실패 뒤 전체 재조회. 판단과 클라이언트 상한을 건너뛰고 숙소를 파는 모든 공급사를 다시 묻는다. 등급 CHECKOUT. */
    fun refreshAll(propertyId: PropertyId, stay: StayQuery): DetailView
}

data class DetailView(
    val property: PropertyInfo,
    /** supplierId 사전순. 저장값이 없는 공급사는 없다 */
    val suppliers: List<SupplierDetail>,
)

data class SupplierDetail(
    /** 05 문서 7절. 응답을 만들 때 다시 읽은 저장값 */
    val stay: SupplierStay,
    val refetch: RefetchOutcome,
)

enum class RefetchOutcome { NOT_NEEDED, REFRESHED, TIMED_OUT, NO_BUDGET, THROTTLED, FAILED, CLIENT_CAP }

/** 모르는 숙소(09 문서 4절). HTTP로 바꾸는 것은 컨트롤러의 일이다. */
class UnknownProperty(val propertyId: PropertyId) : RuntimeException("모르는 숙소: ${propertyId.value}")

/** 저장소에 닿지 않음(09 문서 4절). */
class StoreUnavailable(cause: Throwable? = null) : RuntimeException("저장소에 닿지 않음", cause)
