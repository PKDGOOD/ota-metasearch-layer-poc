package io.github.pkdgood.metasearchlayer.app.config

import io.github.pkdgood.metasearchlayer.app.adapter.registry.AdapterRegistry
import io.github.pkdgood.metasearchlayer.core.model.Catalog
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import io.github.pkdgood.metasearchlayer.core.seed.SupplierSeed
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierIdMapping
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.nio.file.Files
import java.nio.file.Path

@SpringBootTest
class SeedCatalogConfigTest(
    @Autowired private val catalog: Catalog,
    @Autowired private val mapping: SupplierIdMapping,
    @Autowired private val registry: AdapterRegistry,
) {
    @Test
    fun `저장소의 공급사 프로필로 카탈로그와 어댑터 레지스트리를 만든다`() {
        assertThat(registry.supplierIds()).containsExactly(SupplierId("S1"), SupplierId("S2"))
        assertThat(catalog.regions()).isNotEmpty.allMatch { it.value.matches(Regex("rg\\d{3,}")) }
        assertThat(catalog.propertiesOfSupplier(SupplierId("S1"))).hasSize(20000)
    }

    @Test
    fun `Catalog와 SupplierIdMapping은 같은 시드 카탈로그 하나다`() {
        assertThat(mapping).isSameAs(catalog)
    }

    @Test
    fun `프로필 디렉터리의 share를 파일 이름 순으로 읽는다`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("S2.yaml"), "id: S2\nshare: 0.4\n")
        Files.writeString(dir.resolve("S1.yaml"), "id: S1\nshare: 1.0\n")
        Files.writeString(dir.resolve("notes.txt"), "무시한다")

        val shares = SeedCatalogConfig.supplierShares(dir)

        assertThat(shares).containsExactly(SupplierSeed(SupplierId("S1"), 1.0), SupplierSeed(SupplierId("S2"), 0.4))
    }

    @Test
    fun `share가 없는 프로필은 거부한다`(@TempDir dir: Path) {
        Files.writeString(dir.resolve("S1.yaml"), "id: S1\n")

        assertThatThrownBy { SeedCatalogConfig.supplierShares(dir) }.isInstanceOf(IllegalArgumentException::class.java)
    }
}
