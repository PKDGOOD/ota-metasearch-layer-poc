package io.github.pkdgood.metasearchlayer.lab.run

import java.time.LocalDate
import kotlin.math.pow

data class StayCandidate(val checkin: LocalDate, val nights: Int, val adults: Int, val children: Int) {
    val key: String get() = "$checkin:$nights:$adults-$children"
}

/** `load/lib.js`의 `buildStayUniverse`와 같은 알고리즘이다. 순서가 곧 인기 순위(0이 가장 인기). */
object StayUniverse {
    private val occupancies = listOf(2 to 0, 1 to 0, 2 to 1, 3 to 0)

    fun build(seed: Long, size: Int, today: LocalDate): List<StayCandidate> {
        val rand = Mulberry32(seed.toInt())
        return List(size) {
            val offset = 1 + (rand.next() * 60).toInt()
            val nights = 1 + (rand.next() * 3).toInt()
            val (adults, children) = occupancies[(rand.next() * occupancies.size).toInt()]
            StayCandidate(today.plusDays(offset.toLong()), nights, adults, children)
        }
    }

    /** 지역 ID의 표기(`load/lib.js`의 `regionId`와 같다). 03 문서가 정하지 않아 "r" + 0으로 채운 번호로 둔다. */
    fun regionId(index: Int, regions: Int, prefix: String = "r"): String {
        val width = maxOf(2, (regions - 1).toString().length)
        return prefix + index.toString().padStart(width, '0')
    }

    /** 지역 순위와 조합 순위의 편중 가중치 곱이 큰 (지역, 조합) 상위 `count`개. `seen:stays`에 미리 넣을 것. */
    fun top(universe: List<StayCandidate>, regions: Int, regionZipf: Double, comboZipf: Double, count: Int): List<Pair<String, StayCandidate>> {
        if (count <= 0) return emptyList()
        return (0 until regions).flatMap { r -> universe.indices.map { c -> Triple(r, c, 1.0 / (r + 1).toDouble().pow(regionZipf) / (c + 1).toDouble().pow(comboZipf)) } }
            .sortedWith(compareByDescending<Triple<Int, Int, Double>> { it.third }.thenBy { it.first }.thenBy { it.second })
            .take(count)
            .map { (r, c, _) -> regionId(r, regions) to universe[c] }
    }
}

/** mulberry32. JavaScript 구현과 같은 32비트 정수 연산. */
class Mulberry32(seed: Int) {
    private var a = seed

    fun next(): Double {
        a += 0x6d2b79f5
        var t = a
        t = (t xor (t ushr 15)) * (t or 1)
        t = t xor (t + (t xor (t ushr 7)) * (t or 61))
        return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
    }
}
