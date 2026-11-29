package io.github.pkdgood.metasearchlayer.lab.audit

import com.sun.net.httpserver.HttpServer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

class AuditLogAndHttpTest {
    @Test
    fun `type으로 세 종류의 기록을 나눠 읽고 모르는 type은 오류로 끝낸다`() {
        val lines = sequenceOf(
            """{"type":"LIST_SAMPLE","requestId":"r1","atMs":1,"clientId":"c","regionId":"r01","stayKey":"k","items":[{"propertyId":"p1","supplierId":"S1","roomTypeId":"rm","optionId":"o","rateType":"A","totalMinor":100,"confirmedAtMs":5}]}""",
            "",
            """{"type":"COVERAGE_SNAPSHOT","requestId":"r2","atMs":2,"regionId":"r01","stayKey":"k","listablePropertyIds":["p1"]}""",
            """{"type":"QUOTE","requestId":"r3","atMs":3,"clientId":"c","supplierId":"S1","propertyId":"p1","roomTypeId":"rm","optionId":"o","rateType":"A","stayKey":"k","displayedTotalMinor":100,"result":"MATCH","reason":null,"totalMinor":100,"validUntilMs":9}""",
        )

        val log = AuditLog.parse(lines)

        assertThat(log.listSamples.single().items.single().totalMinor).isEqualTo(100)
        assertThat(log.coverageSnapshots.single().listablePropertyIds).containsExactly("p1")
        assertThat(log.quotes.single().result).isEqualTo("MATCH")
        assertThatThrownBy { AuditLog.parse(sequenceOf("""{"type":"X"}""")) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `M24 DETAIL_SAMPLE과 새 필드가 있는 결제 기록과 1단계 결제 기록이 섞여도 모두 읽힌다`() {
        val old = """{"type":"QUOTE","requestId":"q0","atMs":3,"clientId":"c","supplierId":"S1","propertyId":"p1","roomTypeId":"rm","optionId":"o","rateType":"A","stayKey":"k","displayedTotalMinor":100,"result":"MATCH","reason":null,"totalMinor":100,"validUntilMs":9}"""
        val new = """{"type":"QUOTE","requestId":"q1","atMs":4,"clientId":"c","supplierId":"S2","propertyId":"p1","roomTypeId":"rm","optionId":"o","rateType":"A","stayKey":"k","displayedTotalMinor":100,"result":"MATCH","reason":null,"totalMinor":100,"validUntilMs":null,"screenId":"sc1","checkedAtMs":3}"""
        val detail = """{"type":"DETAIL_SAMPLE","requestId":"d1","atMs":2,"clientId":"c","screenId":"sc1","regionId":"rg001","propertyId":"p1","stayKey":"k","listed":{"supplierId":"S1","totalMinor":100,"confirmedAtMs":1,"listedAtMs":0},"suppliers":[{"supplierId":"S1","available":true,"refetch":"REFRESHED","cheapestOptionId":"o","cheapestRateType":"A","cheapestTotalMinor":100,"confirmedAtMs":2},{"supplierId":"S2","available":false,"refetch":"NOT_NEEDED","cheapestOptionId":null,"cheapestRateType":null,"cheapestTotalMinor":null,"confirmedAtMs":1}]}"""
        val noListed = """{"type":"DETAIL_SAMPLE","requestId":"d2","atMs":5,"clientId":"c","screenId":"sc1","regionId":"rg001","propertyId":"p1","stayKey":"k","listed":null,"suppliers":[]}"""

        val log = AuditLog.parse(sequenceOf(old, detail, new, noListed))

        assertThat(log.quotes.map { it.screenId }).containsExactly(null, "sc1")
        assertThat(log.quotes.map { it.checkedAtMs }).containsExactly(null, 3L)
        assertThat(log.detailSamples).hasSize(2)
        assertThat(log.detailSamples[0].listed?.listedAtMs).isEqualTo(0)
        assertThat(log.detailSamples[0].suppliers.map { it.cheapestTotalMinor }).containsExactly(100L, null)
        assertThat(log.detailSamples[1].listed).isNull()
    }

    @Test
    fun `firstPage를 읽고, 없는 예전 기록은 false로 두되 건수를 센다`() {
        fun line(first: String) = """{"type":"LIST_SAMPLE","requestId":"r","atMs":1,"clientId":"c","regionId":"r01","stayKey":"k",$first"items":[]}"""

        val log = AuditLog.parse(sequenceOf(line("\"firstPage\":true,"), line("\"firstPage\":false,"), line("")))

        assertThat(log.listSamples.map { it.firstPage }).containsExactly(true, false, false)
        assertThat(log.listSamplesWithoutFirstPage).isEqualTo(1)
    }

    @Test
    fun `관리용 API 응답을 HTTP로 읽는다`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        fun reply(path: String, body: String) = server.createContext(path) {
            val bytes = body.toByteArray()
            it.sendResponseHeaders(200, bytes.size.toLong())
            it.responseBody.use { out -> out.write(bytes) }
        }
        reply("/admin/truth/option", """{"available":true,"total":184000,"version":1}""")
        reply("/admin/truth/bookable", """{"propertyIds":["p1","p2"]}""")
        reply("/admin/truth/changes", """{"units":10,"changes":3}""")
        reply("/admin/price-checks", """{"items":[{"atMs":5,"propertyId":"p1","optionId":"o","rateType":"A","stayKey":"2027-01-10:2:2-0","available":true,"total":100,"validUntil":9}]}""")
        server.start()
        try {
            val truth = HttpGroundTruth("http://127.0.0.1:${server.address.port}")

            assertThat(truth.option("S1", "p1", "rm", "o", "A", "2027-01-10:2:2-0", 1)).isEqualTo(TruthOption(true, 184_000))
            assertThat(truth.bookable("r01", "2027-01-10:2:2-0", 1)).containsExactlyInAnyOrder("p1", "p2")
            assertThat(truth.changes("S1", 0, 10)).isEqualTo(TruthChanges(10, 3))
            assertThat(truth.priceChecks("S1", 0, 10).single().total).isEqualTo(100)
        } finally {
            server.stop(0)
        }
    }
}
