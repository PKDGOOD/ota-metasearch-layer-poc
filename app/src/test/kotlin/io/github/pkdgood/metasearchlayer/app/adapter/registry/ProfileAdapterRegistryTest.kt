package io.github.pkdgood.metasearchlayer.app.adapter.registry

import io.github.pkdgood.metasearchlayer.app.adapter.FakeSupplierIdMapping
import io.github.pkdgood.metasearchlayer.app.adapter.a.DialectAAdapter
import io.github.pkdgood.metasearchlayer.core.model.RateType
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.supplier.LimitSpec
import io.github.pkdgood.metasearchlayer.core.supplier.PriceCheckSupport
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration

class ProfileAdapterRegistryTest {
    @TempDir
    lateinit var dir: Path

    private fun profileYaml(id: String, dialect: String = "a") = """
        id: $id
        dialect: $dialect
        share: 1.0
        batchSize: 250
        rateTypes: [A, B]
        limit: { kind: rate, permits: 600, per: 60s, windowAligned: true }
        priceCheckValidity: 60s
        latency: { p50: 400ms, p99: 3s }
        errorRate: 0.005
        changeRatePerHour: 0.05
        auth: { key: "test-key-s1", secret: "test-secret-s1" }
        baseUrl: "http://localhost:8081"
    """.trimIndent()

    private fun registry(profiles: List<SupplierProfile>) =
        ProfileAdapterRegistry(profiles, FakeSupplierIdMapping(), Clock.systemUTC(), SimpleMeterRegistry())

    @Test
    fun `프로필 파일에서 능력 선언의 값을 읽는다`() {
        Files.writeString(dir.resolve("S1.yaml"), profileYaml("S1"))

        val profile = SupplierProfile.loadAll(dir).single()

        assertThat(profile.id).isEqualTo(SupplierId("S1"))
        assertThat(profile.dialect).isEqualTo("a")
        assertThat(profile.batchSize).isEqualTo(250)
        assertThat(profile.rateTypes).containsExactly(RateType("A"), RateType("B"))
        assertThat(profile.limit).isEqualTo(LimitSpec.Rate(600, Duration.ofSeconds(60), true))
        assertThat(profile.priceCheckValidity).isEqualTo(Duration.ofSeconds(60))
        assertThat(profile.baseUrl).isEqualTo("http://localhost:8081")
    }

    @Test
    fun `저장소의 deploy suppliers 프로필이 모두 등록된다`() {
        val profiles = SupplierProfile.loadAll(Path.of("..", "deploy", "suppliers"))

        val registry = registry(profiles)

        assertThat(profiles).isNotEmpty()
        assertThat(registry.supplierIds()).containsExactlyElementsOf(profiles.map { it.id })
    }

    @Test
    fun `프로필에 적힌 공급사가 등록되고 어댑터의 능력 선언이 프로필을 따른다`() {
        Files.writeString(dir.resolve("S1.yaml"), profileYaml("S1"))
        Files.writeString(dir.resolve("S2.yaml"), profileYaml("S2"))

        val registry = registry(SupplierProfile.loadAll(dir))

        assertThat(registry.supplierIds()).containsExactly(SupplierId("S1"), SupplierId("S2"))
        val adapter = registry.adapter(SupplierId("S2"))
        assertThat(adapter).isInstanceOf(DialectAAdapter::class.java)
        assertThat(adapter.supplierId).isEqualTo(SupplierId("S2"))
        assertThat(adapter.capabilities.batchSize).isEqualTo(250)
        assertThat(adapter.capabilities.limit).isEqualTo(LimitSpec.Rate(600, Duration.ofSeconds(60), true))
        assertThat(adapter.capabilities.priceCheck).isEqualTo(PriceCheckSupport.Dedicated(Duration.ofSeconds(60)))
    }

    @Test
    fun `등록되지 않은 공급사를 찾으면 NoSuchElementException이다`() {
        val registry = registry(emptyList())

        assertThatThrownBy { registry.adapter(SupplierId("S9")) }.isInstanceOf(NoSuchElementException::class.java)
    }

    @Test
    fun `알 수 없는 방언은 만들 때 거부한다`() {
        Files.writeString(dir.resolve("S1.yaml"), profileYaml("S1", dialect = "z"))

        assertThatThrownBy { registry(SupplierProfile.loadAll(dir)) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("z")
    }

    @Test
    fun `공급사 ID가 겹치면 거부한다`() {
        Files.writeString(dir.resolve("a.yaml"), profileYaml("S1"))
        Files.writeString(dir.resolve("b.yaml"), profileYaml("S1"))

        assertThatThrownBy { registry(SupplierProfile.loadAll(dir)) }.isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun `필수 필드가 빠진 프로필은 파일 이름과 함께 거부한다`() {
        Files.writeString(dir.resolve("S1.yaml"), "id: S1\ndialect: a\n")

        assertThatThrownBy { SupplierProfile.loadAll(dir) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("S1.yaml")
    }

    @Test
    fun `rateTypes가 빈 프로필은 거부한다`() {
        Files.writeString(dir.resolve("S1.yaml"), profileYaml("S1").replace("rateTypes: [A, B]", "rateTypes: []"))

        assertThatThrownBy { SupplierProfile.loadAll(dir) }
            .isInstanceOf(IllegalArgumentException::class.java)
            .hasMessageContaining("rateTypes")
    }

    @Test
    fun `batchSize, limit permits, limit per가 0 이하인 프로필은 거부한다`() {
        val broken = mapOf(
            "batchSize: 250" to "batchSize: 0",
            "permits: 600" to "permits: 0",
            "per: 60s" to "per: 0s",
        )
        for ((from, to) in broken) {
            Files.writeString(dir.resolve("S1.yaml"), profileYaml("S1").replace(from, to))

            assertThatThrownBy { SupplierProfile.loadAll(dir) }
                .describedAs(to).isInstanceOf(IllegalArgumentException::class.java)
        }
    }

    @Test
    fun `시간 표기를 해석한다`() {
        assertThat(SupplierProfile.parseDuration("400ms")).isEqualTo(Duration.ofMillis(400))
        assertThat(SupplierProfile.parseDuration("3s")).isEqualTo(Duration.ofSeconds(3))
        assertThat(SupplierProfile.parseDuration("2m")).isEqualTo(Duration.ofMinutes(2))
        assertThatThrownBy { SupplierProfile.parseDuration("3 sec") }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
