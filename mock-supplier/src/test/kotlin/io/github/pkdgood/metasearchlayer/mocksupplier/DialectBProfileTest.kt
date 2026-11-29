package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.mocksupplier.engine.LatencySampler
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.ProfileLoader
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.util.SplittableRandom
import java.util.random.RandomGenerator

class DialectBProfileTest {
    private val validB = """
        id: S2
        dialect: b
        share: 0.35
        batchSize: 1
        rateTypes: [A]
        limit: { kind: rate, permits: 10, per: 1s, windowAligned: true, blockFor: 60s }
        latency: { p50: 100ms, p99: 500ms }
        errorRate: 0.005
        changeRatePerHour: 0.05
        auth: { key: "test-key-s2" }
        baseUrl: "http://mock-supplier:8081"
    """.trimIndent()

    private val validA = """
        id: S1
        dialect: a
        share: 1.0
        batchSize: 250
        rateTypes: [A, B]
        limit: { kind: rate, permits: 600, per: 60s, windowAligned: true }
        priceCheckValidity: 60s
        latency: { p50: 400ms, p99: 3s }
        errorRate: 0.005
        changeRatePerHour: 0.05
        auth: { key: "test-key-s1", secret: "test-secret-s1" }
        baseUrl: "http://mock-supplier:8081"
    """.trimIndent()

    @Test
    fun `방언 B의 프로필은 priceCheckValidity와 auth secret 없이 읽힌다`() {
        val profile = ProfileLoader.parse(validB)

        assertThat(profile.dialect).isEqualTo("b")
        assertThat(profile.batchSize).isEqualTo(1)
        assertThat(profile.rateTypes).containsExactly("A")
        assertThat(profile.limit.perMs).isEqualTo(1_000)
        assertThat(profile.blockForMs).isEqualTo(60_000)
        assertThat(profile.auth.key).isEqualTo("test-key-s2")
        assertThat(profile.auth.secret).isNull()
    }

    @Test
    fun `방언 B의 priceCheckValidity는 있어도 읽지 않는다`() {
        val profile = ProfileLoader.parse(validB + "\npriceCheckValidity: 30s")

        assertThat(profile.dialect).isEqualTo("b")
    }

    /** MB16 */
    @Test
    fun `방언 B의 프로필에 blockFor가 없으면 거부한다`() {
        assertThatThrownBy { ProfileLoader.parse(validB.replace(", blockFor: 60s", "")) }.isInstanceOf(Exception::class.java)
    }

    /** MB16 */
    @Test
    fun `방언 B의 batchSize가 1이 아니면 거부한다`() {
        assertThatThrownBy { ProfileLoader.parse(validB.replace("batchSize: 1", "batchSize: 2")) }.isInstanceOf(Exception::class.java)
    }

    /** MB16 */
    @Test
    fun `방언 B의 rateTypes가 A 하나가 아니면 거부한다`() {
        assertThatThrownBy { ProfileLoader.parse(validB.replace("rateTypes: [A]", "rateTypes: [A, B]")) }.isInstanceOf(Exception::class.java)
        assertThatThrownBy { ProfileLoader.parse(validB.replace("rateTypes: [A]", "rateTypes: [B]")) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `방언 B의 auth key가 없으면 거부한다`() {
        assertThatThrownBy { ProfileLoader.parse(validB.replace("""auth: { key: "test-key-s2" }""", "auth: { }")) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `방언 A는 priceCheckValidity와 auth secret이 여전히 필수다`() {
        assertThat(ProfileLoader.parse(validA).priceCheckValidityMs).isEqualTo(60_000)
        assertThatThrownBy { ProfileLoader.parse(validA.replace("priceCheckValidity: 60s\n", "")) }.isInstanceOf(Exception::class.java)
        assertThatThrownBy { ProfileLoader.parse(validA.replace(""", secret: "test-secret-s1"""", "")) }.isInstanceOf(Exception::class.java)
    }

    /** MB12: 방언 A의 지연 테스트(SupplierProfileTest)와 같은 방법으로 B 프로필의 값(100ms, 500ms)을 맞춘다 */
    @Test
    fun `방언 B 프로필의 지연 표본은 p50 100ms, p99 500ms에 가깝다`() {
        val profile = ProfileLoader.parse(validB)
        val sampler = LatencySampler(profile.latency.p50Ms, profile.latency.p99Ms)
        val random: RandomGenerator = SplittableRandom(1)

        val samples = (1..50_000).map { sampler.sampleMs(random) }.sorted()

        assertThat(samples[samples.size / 2].toDouble()).isBetween(95.0, 105.0)
        assertThat(samples[(samples.size * 0.99).toInt()].toDouble()).isBetween(450.0, 550.0)
    }
}
