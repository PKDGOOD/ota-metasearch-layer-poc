package io.github.pkdgood.metasearchlayer.core.seed

/**
 * (seed, 종류, 번호...)에서 값을 뽑는 해시. 공유하는 난수 상태가 없으므로 뽑는 순서와 무관하게 같은 값이 나온다.
 */
object SeedHash {
    private const val GOLDEN = -0x61c8864680b583ebL

    private fun mix(value: Long): Long {
        var z = value + GOLDEN
        z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
        z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
        return z xor (z ushr 31)
    }

    /** 문자열의 64비트 FNV-1a. 종류와 문자열 키를 숫자로 바꿀 때 쓴다. */
    fun fnv(text: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (b in text.toByteArray(Charsets.UTF_8)) {
            h = (h xor (b.toLong() and 0xff)) * 0x100000001b3L
        }
        return h
    }

    fun hash(seed: Long, kind: String, vararg parts: Long): Long {
        var h = mix(seed xor fnv(kind))
        for (p in parts) h = mix(h xor p)
        return h
    }

    /** [0, 1) */
    fun unit(seed: Long, kind: String, vararg parts: Long): Double =
        (hash(seed, kind, *parts) ushr 11) * (1.0 / (1L shl 53))

    /** [from, to] 닫힌 구간의 정수 */
    fun int(seed: Long, kind: String, from: Int, to: Int, vararg parts: Long): Int =
        from + (unit(seed, kind, *parts) * (to - from + 1)).toInt().coerceAtMost(to - from)
}
