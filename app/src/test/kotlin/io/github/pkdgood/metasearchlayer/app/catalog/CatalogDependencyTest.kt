package io.github.pkdgood.metasearchlayer.app.catalog

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import org.junit.jupiter.api.Test

/** A7의 컴파일 시점 쪽. app.catalog는 게이트웨이, 어댑터, 예산을 참조하지 않는다(구조 규칙 R5). */
class CatalogDependencyTest {
    @Test
    fun `A7 app_catalog는 게이트웨이, 어댑터, 예산을 참조하지 않는다 (탐색 표시만 예외)`() {
        val classes = ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages("io.github.pkdgood.metasearchlayer.app")

        val notBrowseMarker = object : DescribedPredicate<JavaClass>("BrowseMarker가 아닌 것") {
            override fun test(input: JavaClass) = input.name != BrowseMarker::class.java.name
        }

        noClasses().that().resideInAPackage("..app.catalog..")
            .should().dependOnClassesThat(
                notBrowseMarker.and(
                    JavaClass.Predicates.resideInAnyPackage("..app.gateway..", "..app.adapter..", "..app.budget.."),
                ),
            )
            .check(classes)
    }
}
