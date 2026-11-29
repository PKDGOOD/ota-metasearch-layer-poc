package io.github.pkdgood.metasearchlayer.app.partner

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import io.github.pkdgood.metasearchlayer.app.gateway.BrowseMarker
import org.junit.jupiter.api.Test

/** N7의 컴파일 시점 쪽. app.partner는 공급사로 나가는 길을 참조하지 않는다(구조 규칙 R7). */
class PartnerDependencyTest {
    @Test
    fun `N7 app_partner는 게이트웨이, 어댑터, 예산, 리스트 대기, 상세를 참조하지 않는다 (탐색 표시만 예외)`() {
        val classes = ClassFileImporter()
            .withImportOption(ImportOption.DoNotIncludeTests())
            .importPackages("io.github.pkdgood.metasearchlayer.app")

        val notBrowseMarker = object : DescribedPredicate<JavaClass>("BrowseMarker가 아닌 것") {
            override fun test(input: JavaClass) = input.name != BrowseMarker::class.java.name
        }

        noClasses().that().resideInAPackage("..app.partner..")
            .should().dependOnClassesThat(
                notBrowseMarker.and(
                    JavaClass.Predicates.resideInAnyPackage(
                        "..app.gateway..", "..app.adapter..", "..app.budget..", "..app.listwait..", "..app.detail..",
                    ),
                ),
            )
            .check(classes)
    }
}
