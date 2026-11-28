package io.github.pkdgood.metasearchlayer.app.audit

/** 요청을 대조용 기록의 표본으로 뽑을지 `requestId`의 해시로 정한다. 같은 요청은 항상 같은 답을 얻는다. */
class AuditSampler(private val properties: AuditProperties) {
    fun sampleList(requestId: String): Boolean = hit(requestId, LIST_SALT, properties.listSampleRate)

    fun sampleCoverage(requestId: String): Boolean = hit(requestId, COVERAGE_SALT, properties.coverageSampleRate)

    private fun hit(requestId: String, salt: String, rate: Double): Boolean {
        if (rate <= 0.0) return false
        if (rate >= 1.0) return true
        val h = "$salt:$requestId".hashCode().toLong() and 0xFFFFFFFFL
        // 문자열 해시는 하위 비트가 고르지 않을 수 있어 한 번 섞는다.
        val mixed = (h * 2654435761L) and 0xFFFFFFFFL
        return mixed.toDouble() / 4294967296.0 < rate
    }

    private companion object {
        const val LIST_SALT = "list"
        const val COVERAGE_SALT = "coverage"
    }
}
