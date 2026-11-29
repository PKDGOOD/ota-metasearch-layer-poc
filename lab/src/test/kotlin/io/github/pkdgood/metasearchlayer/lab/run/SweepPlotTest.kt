package io.github.pkdgood.metasearchlayer.lab.run

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import javax.xml.parsers.DocumentBuilderFactory

class SweepPlotTest {
    @TempDir
    lateinit var tmp: Path

    private val header = "traffic.demandToBudget,resultDir,pass,listInclusionRate,listInclusionTop80,realtimeMatchRate," +
        "supplierCallsPerSec,legacyCallsPerSec,demandToBudgetActual,theoreticalFreshness,pricesPerCall,listP95Ms," +
        "storeMemoryMaxBytes,emptyListWithBookable,supplierLimitPerSec"

    private val csv = listOf(
        header,
        "0.5,results/a,true,0.95,0.99,0.9,40,50,0.5,0.6,12,40,100000000,0,100",
        "2,results/b,false,0.7,0.9,0.8,95,200,2,0.4,12,45,100000000,0,100",
        "10,results/c,error,,,,,,,,,,,,",
    ).joinToString("\n", postfix = "\n")

    @Test
    fun `작은 CSV로 SVG를 만들고 CSV와 같은 디렉터리에 둔다`() {
        val file = tmp.resolve("sweep.csv").also { Files.writeString(it, csv) }

        val out = SweepPlot.plot(file)

        assertThat(out).isEqualTo(tmp.resolve("sweep.svg"))
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(out.toFile())
        assertThat(doc.documentElement.tagName).isEqualTo("svg")
    }

    @Test
    fun `축 눈금과 선 다섯 개와 범례와 제목이 들어 있다`() {
        val svg = SweepPlot.render(csv, "relaxed-sweep-x")

        assertThat(svg).contains("class=\"title\"").contains("traffic.demandToBudget").contains("relaxed-sweep-x")
        assertThat(svg).contains("axis-left").contains("axis-right").contains("axis-x")
        assertThat(Regex("data-series=\"([A-Za-z]+)\"").findAll(svg).map { it.groupValues[1] }.toList())
            .containsExactly("listInclusionRate", "realtimeMatchRate", "supplierCallsPerSec", "legacyCallsPerSec", "supplierLimitPerSec")
        val legend = svg.substringAfter("class=\"legend\"")
        assertThat(legend).contains("listInclusionRate").contains("realtimeMatchRate").contains("supplierCallsPerSec")
            .contains("legacyCallsPerSec").contains("공급사 한도 합")
        // 가로축 눈금은 스윕한 값, 왼쪽 축은 0 ~ 1, 오른쪽 축은 200 이상으로 올림한 최대
        val xAxis = svg.substringAfter("axis-x").substringBefore("</g>")
        assertThat(xAxis).contains(">0.5<").contains(">2<").contains(">10<")
        assertThat(svg.substringAfter("axis-left").substringBefore("</g>")).contains(">0<").contains(">1<")
        assertThat(svg.substringAfter("axis-right").substringBefore("</g>")).contains(">200<")
    }

    @Test
    fun `값이 빠진 행에서는 점을 찍지 않고 선을 끊는다`() {
        val svg = SweepPlot.render(csv, "x")

        val group = svg.substringAfter("data-series=\"listInclusionRate\"").substringBefore("</g>")
        assertThat(Regex("<circle").findAll(group).count()).isEqualTo(2)
        assertThat(Regex("<polyline").findAll(group).count()).isEqualTo(1)
    }

    @Test
    fun `행이 하나뿐이어도 그린다`() {
        val svg = SweepPlot.render(header + "\n1,results/a,true,0.9,0.9,0.9,10,20,1,0.5,1,1,1,0,20\n", "x")

        assertThat(svg).contains("<circle")
    }

    @Test
    fun `필요한 열이 없거나 행이 없으면 오류다`() {
        assertThatThrownBy { SweepPlot.render("v,pass\n1,true\n", "x") }.hasMessageContaining("열이 없다")
        assertThatThrownBy { SweepPlot.render("$header\n", "x") }.hasMessageContaining("행이 없는")
    }

    @Test
    fun `plot 명령은 없는 파일이면 2로 끝난다`() {
        assertThat(io.github.pkdgood.metasearchlayer.lab.execute(listOf("plot", tmp.resolve("none.csv").toString()))).isEqualTo(2)
    }

    private val header2 = "$header,firstSelectionFailureRate,idealFailureRate,theoreticalLimit.binaryOptimal"

    private fun csv2(first: String) = listOf(
        header2,
        "$first,results/a,true,0.95,0.99,0.9,40,50,0.5,0.6,12,40,100000000,0,100,0.04,0.03,0.92",
        "b,results/b,true,0.7,0.9,0.8,95,200,2,0.4,12,45,100000000,0,100,0.1,0.06,0.85",
    ).joinToString("\n", postfix = "\n")

    @Test
    fun `2단계 CSV는 선택 실패율과 이상선 그래프를 따로 그리고 기존 그래프에 이론 한계 선을 더한다`() {
        val csv = csv2("a")

        val main = SweepPlot.render(csv, "x")
        val selection = SweepPlot.renderSelection(csv, "x")!!

        assertThat(Regex("data-series=\"([A-Za-z.]+)\"").findAll(main).map { it.groupValues[1] }.toList())
            .containsExactly("listInclusionRate", "realtimeMatchRate", "theoreticalLimit.binaryOptimal", "supplierCallsPerSec", "legacyCallsPerSec", "supplierLimitPerSec")
        assertThat(Regex("data-series=\"([A-Za-z.]+)\"").findAll(selection).map { it.groupValues[1] }.toList())
            .containsExactly("firstSelectionFailureRate", "idealFailureRate")
        assertThat(selection).contains("이상선").doesNotContain("axis-right")
        // 왼쪽 축은 데이터에 맞춘다: 최대 0.1
        assertThat(selection.substringAfter("axis-left").substringBefore("</g>")).contains(">0.1<")
    }

    @Test
    fun `가로축이 범주이면 선 없이 점만 찍는다`() {
        val svg = SweepPlot.render(csv2("uniform"), "x")

        assertThat(svg).contains("<circle").doesNotContain("<polyline")
    }

    @Test
    fun `1단계 CSV는 선택 실패율 그래프를 만들지 않고 파일도 쓰지 않는다`() {
        val file = tmp.resolve("sweep.csv").also { Files.writeString(it, csv) }

        assertThat(SweepPlot.renderSelection(csv, "x")).isNull()
        assertThat(SweepPlot.plotSelection(file)).isNull()
        assertThat(Files.exists(tmp.resolve("sweep-selection.svg"))).isFalse()
    }

    @Test
    fun `2단계 CSV의 선택 실패율 그래프는 같은 디렉터리에 selection svg로 쓴다`() {
        val file = tmp.resolve("sweep.csv").also { Files.writeString(it, csv2("a")) }

        assertThat(SweepPlot.plotSelection(file)).isEqualTo(tmp.resolve("sweep-selection.svg"))
    }
}
