package io.github.pkdgood.metasearchlayer.lab.run

import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/**
 * 08 문서 8절. `sweep.csv`를 SVG 한 장으로 그린다. 외부 라이브러리 없이 문자열로 만든다.
 *
 * 가로축은 스윕한 값(CSV 첫 열)이고, 값 사이를 같은 간격으로 놓는다(값이 로그 간격이어도 읽기 쉽다).
 * 왼쪽 축은 0 ~ 1의 비율(`listInclusionRate`, `realtimeMatchRate`), 오른쪽 축은 초당 호출 수
 * (`supplierCallsPerSec`, `legacyCallsPerSec`, 공급사 한도 합).
 */
object SweepPlot {
    private class Series(val column: String, val label: String, val color: String, val dash: String?, val rightAxis: Boolean, val optional: Boolean = false)

    private val series = listOf(
        Series("listInclusionRate", "listInclusionRate (왼쪽 축)", "#1b6ca8", null, false),
        Series("realtimeMatchRate", "realtimeMatchRate (왼쪽 축)", "#2a9d5c", null, false),
        // 2단계(08 문서 8절): realtimeMatchRate 옆의 이론 한계. 1단계 CSV에는 열이 없어서 그리지 않는다
        Series("theoreticalLimit.binaryOptimal", "이론 한계 binary-optimal (왼쪽 축)", "#2a9d5c", "2 3", false, optional = true),
        Series("supplierCallsPerSec", "supplierCallsPerSec (오른쪽 축)", "#d1601f", null, true),
        Series("legacyCallsPerSec", "legacyCallsPerSec (오른쪽 축)", "#7a4fb5", "6 4", true),
        Series("supplierLimitPerSec", "공급사 한도 합 (오른쪽 축)", "#555555", "2 3", true),
    )

    /** 선택 실패율 그래프(08 문서 8절): 실제 선택 실패율과 이상선. 두 열 모두 비율이다. */
    private val selectionSeries = listOf(
        Series("firstSelectionFailureRate", "firstSelectionFailureRate", "#c0392b", null, false),
        Series("idealFailureRate", "idealFailureRate (이상선)", "#555555", "6 4", false),
    )

    private const val W = 780
    private const val H = 500
    private const val LEFT = 70.0
    private const val RIGHT = 700.0
    private const val TOP = 56.0
    private const val BOTTOM = 330.0

    /** `csv`와 같은 디렉터리에 `<csv 이름>.svg`를 쓰고 그 경로를 돌려준다. */
    fun plot(csv: Path): Path {
        val svg = render(Files.readString(csv), csv.toAbsolutePath().parent?.fileName?.toString().orEmpty())
        val out = csv.resolveSibling(csv.fileName.toString().removeSuffix(".csv") + ".svg")
        Files.writeString(out, svg)
        return out
    }

    /** 선택 실패율 그래프를 `<csv 이름>-selection.svg`로 쓴다. 1단계 CSV처럼 열이 없거나 값이 하나도 없으면 쓰지 않고 null. */
    fun plotSelection(csv: Path): Path? {
        val svg = renderSelection(Files.readString(csv), csv.toAbsolutePath().parent?.fileName?.toString().orEmpty()) ?: return null
        val out = csv.resolveSibling(csv.fileName.toString().removeSuffix(".csv") + "-selection.svg")
        Files.writeString(out, svg)
        return out
    }

    fun renderSelection(csvText: String, name: String): String? {
        val header = csvText.lines().firstOrNull()?.split(",") ?: return null
        if (selectionSeries.any { it.column !in header }) return null
        val rows = csvText.lines().filter { it.isNotBlank() }.drop(1).map { it.split(",") }
        val any = rows.any { r -> selectionSeries.any { r.getOrNull(header.indexOf(it.column))?.toDoubleOrNull() != null } }
        return if (any) render(csvText, name, selectionSeries, "선택 실패율") else null
    }

    fun render(csvText: String, name: String): String = render(csvText, name, series, null)

    private fun render(csvText: String, name: String, allSeries: List<Series>, titleSuffix: String?): String {
        val selection = titleSuffix != null
        val lines = csvText.lines().filter { it.isNotBlank() }
        require(lines.size >= 2) { "행이 없는 CSV다" }
        val header = lines.first().split(",")
        val rows = lines.drop(1).map { it.split(",") }
        val labels = rows.map { it[0] }
        val header0 = csvText.lines().first().split(",")
        val series = allSeries.filter { !it.optional || it.column in header0 }
        val missing = series.map { it.column }.filter { it !in header }
        require(missing.isEmpty()) { "CSV에 열이 없다: $missing" }
        val values = series.associateWith { s -> rows.map { it.getOrNull(header.indexOf(s.column))?.toDoubleOrNull() } }

        val rightMax = niceMax(series.filter { it.rightAxis }.flatMap { values.getValue(it) }.filterNotNull().maxOrNull() ?: 1.0)
        // 선택 실패율 그래프는 값이 작아서 왼쪽 축을 데이터에 맞춘다. 비율 그래프는 0 ~ 1이다
        val leftMax = if (selection) niceMax(series.filter { !it.rightAxis }.flatMap { values.getValue(it) }.filterNotNull().maxOrNull() ?: 1.0) else 1.0
        // 값이 숫자가 아니면(sync.policy 같은 범주) 선 대신 점만 찍는다
        val categorical = labels.any { it.toDoubleOrNull() == null }
        val xs = labels.indices.map { i -> if (labels.size == 1) (LEFT + RIGHT) / 2 else LEFT + (RIGHT - LEFT) * i / (labels.size - 1) }
        fun y(v: Double, max: Double) = BOTTOM - (BOTTOM - TOP) * (v / max).coerceIn(0.0, 1.0)

        val sb = StringBuilder()
        sb.append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $W $H" width="$W" height="$H" font-family="sans-serif" font-size="12">""").append('\n')
        sb.append("""<rect width="$W" height="$H" fill="#ffffff"/>""").append('\n')
        sb.append("""<text class="title" x="${W / 2}" y="26" text-anchor="middle" font-size="16" font-weight="bold">${esc("스윕: ${header[0]} ($name)" + (titleSuffix?.let { " - $it" } ?: ""))}</text>""").append('\n')

        sb.append("""<g class="grid" stroke="#e3e3e3">""")
        for (k in 0..5) sb.append("""<line x1="$LEFT" x2="$RIGHT" y1="${n(BOTTOM - (BOTTOM - TOP) * k / 5)}" y2="${n(BOTTOM - (BOTTOM - TOP) * k / 5)}"/>""")
        sb.append("</g>\n")

        sb.append("""<g class="axis axis-left" stroke="#333" fill="#333"><line x1="$LEFT" x2="$LEFT" y1="$TOP" y2="$BOTTOM"/>""")
        for (k in 0..5) {
            val yy = n(BOTTOM - (BOTTOM - TOP) * k / 5)
            sb.append("""<line x1="${LEFT - 5}" x2="$LEFT" y1="$yy" y2="$yy"/><text x="${LEFT - 9}" y="${n(yy.toDouble() + 4)}" text-anchor="end" stroke="none">${tick(leftMax * k / 5)}</text>""")
        }
        sb.append("""<text x="18" y="${(TOP + BOTTOM) / 2}" text-anchor="middle" stroke="none" transform="rotate(-90 18 ${(TOP + BOTTOM) / 2})">${if (selection) "비율" else "비율 (0 ~ 1)"}</text></g>""").append('\n')

        if (series.any { it.rightAxis }) {
            sb.append("""<g class="axis axis-right" stroke="#333" fill="#333"><line x1="$RIGHT" x2="$RIGHT" y1="$TOP" y2="$BOTTOM"/>""")
            for (k in 0..5) {
                val yy = n(BOTTOM - (BOTTOM - TOP) * k / 5)
                sb.append("""<line x1="$RIGHT" x2="${RIGHT + 5}" y1="$yy" y2="$yy"/><text x="${RIGHT + 9}" y="${n(yy.toDouble() + 4)}" stroke="none">${tick(rightMax * k / 5)}</text>""")
            }
            sb.append("""<text x="${W - 14}" y="${(TOP + BOTTOM) / 2}" text-anchor="middle" stroke="none" transform="rotate(90 ${W - 14} ${(TOP + BOTTOM) / 2})">초당 호출 수</text></g>""").append('\n')
        }

        sb.append("""<g class="axis axis-x" stroke="#333" fill="#333"><line x1="$LEFT" x2="$RIGHT" y1="$BOTTOM" y2="$BOTTOM"/>""")
        labels.forEachIndexed { i, label ->
            sb.append("""<line x1="${n(xs[i])}" x2="${n(xs[i])}" y1="$BOTTOM" y2="${BOTTOM + 5}"/><text x="${n(xs[i])}" y="${BOTTOM + 20}" text-anchor="middle" stroke="none">${esc(label)}</text>""")
        }
        sb.append("""<text x="${(LEFT + RIGHT) / 2}" y="${BOTTOM + 44}" text-anchor="middle" stroke="none">${esc(header[0])}</text></g>""").append('\n')

        for (s in series) {
            val max = if (s.rightAxis) rightMax else leftMax
            val dash = s.dash?.let { """ stroke-dasharray="$it"""" }.orEmpty()
            sb.append("""<g class="line" data-series="${s.column}" stroke="${s.color}" fill="${s.color}">""")
            // 값이 빠진 점(실패한 실행)에서 선을 끊는다
            var run = mutableListOf<String>()
            fun flush() {
                if (run.size > 1 && !categorical) sb.append("""<polyline fill="none" stroke-width="2"$dash points="${run.joinToString(" ")}"/>""")
                run = mutableListOf()
            }
            values.getValue(s).forEachIndexed { i, v ->
                if (v == null) flush() else {
                    run += "${n(xs[i])},${n(y(v, max))}"
                    sb.append("""<circle cx="${n(xs[i])}" cy="${n(y(v, max))}" r="3" stroke="none"/>""")
                }
            }
            flush()
            sb.append("</g>\n")
        }

        sb.append("""<g class="legend" font-size="12">""")
        series.forEachIndexed { i, s ->
            val lx = 70 + (i % 3) * 230
            val ly = 404 + (i / 3) * 24
            val dash = s.dash?.let { """ stroke-dasharray="$it"""" }.orEmpty()
            sb.append("""<line x1="$lx" x2="${lx + 28}" y1="$ly" y2="$ly" stroke="${s.color}" stroke-width="2"$dash/><text x="${lx + 34}" y="${ly + 4}">${esc(s.label)}</text>""")
        }
        sb.append("</g>\n</svg>\n")
        return sb.toString()
    }

    /** 1, 2, 5 × 10^k 가운데 `max` 이상인 가장 작은 값 */
    private fun niceMax(max: Double): Double {
        if (max <= 0) return 1.0
        val p = 10.0.pow(floor(log10(max)))
        return listOf(1.0, 2.0, 5.0, 10.0).map { it * p }.first { it >= max - 1e-9 }
    }

    private fun tick(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else String.format(java.util.Locale.ROOT, "%.4f", v).trimEnd('0').trimEnd('.')

    private fun n(v: Double): String = String.format(java.util.Locale.ROOT, "%.1f", v).trimEnd('0').trimEnd('.')

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
