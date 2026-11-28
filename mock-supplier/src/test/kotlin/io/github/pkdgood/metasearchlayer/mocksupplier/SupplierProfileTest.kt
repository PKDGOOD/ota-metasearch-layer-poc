package io.github.pkdgood.metasearchlayer.mocksupplier

import io.github.pkdgood.metasearchlayer.mocksupplier.engine.LatencySampler
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.ProfileLoader
import io.github.pkdgood.metasearchlayer.mocksupplier.profile.parseDurationMs
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.SplittableRandom
import java.util.random.RandomGenerator

class SupplierProfileTest {
    @Test
    fun `저장소의 S1 프로필이 03 문서의 예와 같은 값으로 읽힌다`() {
        val profile = ProfileLoader.parse(Files.readString(Path.of("../deploy/suppliers/S1.yaml")))

        assertThat(profile.id).isEqualTo("S1")
        assertThat(profile.dialect).isEqualTo("a")
        assertThat(profile.share).isEqualTo(1.0)
        assertThat(profile.batchSize).isEqualTo(250)
        assertThat(profile.rateTypes).containsExactly("A", "B")
        assertThat(profile.limit.kind).isEqualTo("rate")
        assertThat(profile.limit.permits).isEqualTo(600)
        assertThat(profile.limit.perMs).isEqualTo(60_000)
        assertThat(profile.limit.windowAligned).isTrue()
        assertThat(profile.priceCheckValidityMs).isEqualTo(60_000)
        assertThat(profile.latency.p50Ms).isEqualTo(400)
        assertThat(profile.latency.p99Ms).isEqualTo(3_000)
        assertThat(profile.errorRate).isEqualTo(0.005)
        assertThat(profile.changeRatePerHour).isEqualTo(0.05)
        assertThat(profile.auth.key).isEqualTo("test-key-s1")
        assertThat(profile.auth.secret).isEqualTo("test-secret-s1")
    }

    @Test
    fun `디렉터리의 프로필을 모두 읽는다`() {
        val profiles = ProfileLoader.loadDirectory("src/test/resources/suppliers")

        assertThat(profiles.map { it.id }).containsExactly("S1", "S2", "S3", "S4")
    }

    @Test
    fun `시간 표기를 밀리초로 바꾼다`() {
        assertThat(parseDurationMs("400ms")).isEqualTo(400)
        assertThat(parseDurationMs("3s")).isEqualTo(3_000)
        assertThat(parseDurationMs("5m")).isEqualTo(300_000)
        assertThat(parseDurationMs("1h")).isEqualTo(3_600_000)
        assertThatThrownBy { parseDurationMs("soon") }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `묶음 크기가 1보다 작거나 요금 유형이 없는 프로필은 읽지 못한다`() {
        val yaml = Files.readString(Path.of("../deploy/suppliers/S1.yaml"))

        assertThatThrownBy { ProfileLoader.parse(yaml.replace("batchSize: 250", "batchSize: 0")) }.isInstanceOf(Exception::class.java)
        assertThatThrownBy { ProfileLoader.parse(yaml.replace("rateTypes: [A, B]", "rateTypes: []")) }.isInstanceOf(Exception::class.java)
    }

    @Test
    fun `지연 표본의 중앙값과 99번째 백분위가 프로필 값에 가깝다`() {
        val sampler = LatencySampler(p50Ms = 400, p99Ms = 3_000)
        val random: RandomGenerator = SplittableRandom(1)

        val samples = (1..50_000).map { sampler.sampleMs(random) }.sorted()

        assertThat(samples[samples.size / 2].toDouble()).isBetween(380.0, 420.0)
        assertThat(samples[(samples.size * 0.99).toInt()].toDouble()).isBetween(2_700.0, 3_300.0)
    }

    @Test
    fun `지연 배율은 표본 전체에 곱해진다`() {
        val sampler = LatencySampler(p50Ms = 400, p99Ms = 3_000)

        val base = sampler.sampleMs(SplittableRandom(9))
        val doubled = sampler.sampleMs(SplittableRandom(9), 2.0)

        assertThat(doubled).isBetween(base * 2 - 1, base * 2 + 1)
    }

    @Test
    fun `p99가 p50 이하면 지연은 늘 p50이다`() {
        val sampler = LatencySampler(p50Ms = 200, p99Ms = 200)

        assertThat((1..100).map { sampler.sampleMs(SplittableRandom(it.toLong())) }.toSet()).containsExactly(200L)
    }
}
