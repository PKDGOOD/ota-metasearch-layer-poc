package io.github.pkdgood.metasearchlayer.app

import com.tngtech.archunit.base.DescribedPredicate
import com.tngtech.archunit.core.domain.Dependency
import com.tngtech.archunit.core.domain.JavaCall
import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo
import com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchCondition
import com.tngtech.archunit.lang.ConditionEvents
import com.tngtech.archunit.lang.SimpleConditionEvent
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import io.github.pkdgood.metasearchlayer.app.store.PriceStoreWriter
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import org.junit.jupiter.api.Test

/**
 * 의존 규칙 R1 ~ R6(00 문서). 테스트 코드는 검사하지 않는다.
 * 규칙에 쓰는 패키지가 아직 없어도(catalog 등) 실패하지 않도록 allowEmptyShould를 켠다.
 */
class ArchitectureTest {
    private val root = "io.github.pkdgood.metasearchlayer"

    private val classes = ClassFileImporter()
        .withImportOption(ImportOption.DoNotIncludeTests())
        .importPackages("$root.app", "$root.core")

    @Test
    fun `R1 - 공급사로 나가는 HTTP 클라이언트는 adapter 패키지에서만 쓴다`() {
        noClasses().that().resideOutsideOfPackage("$root.app.adapter..")
            .should().dependOnClassesThat().haveFullyQualifiedName("java.net.http.HttpClient")
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `R2 - 방언 패키지를 참조할 수 있는 것은 같은 방언과 adapter registry뿐이다`() {
        val dialect = Regex("""\Q$root.app.adapter.\E([^.]+)(\..*)?""")
        fun dialectOf(c: JavaClass): String? =
            dialect.matchEntire(c.packageName)?.groupValues?.get(1)?.takeIf { it != "registry" }

        val condition = object : ArchCondition<JavaClass>("다른 방언 패키지를 참조하지 않는다") {
            override fun check(origin: JavaClass, events: ConditionEvents) {
                val originDialect = dialectOf(origin)
                val inRegistry = origin.packageName.startsWith("$root.app.adapter.registry")
                for (dep: Dependency in origin.directDependenciesFromSelf) {
                    val targetDialect = dialectOf(dep.targetClass) ?: continue
                    if (inRegistry || originDialect == targetDialect) continue
                    events.add(SimpleConditionEvent.violated(dep, dep.description))
                }
            }
        }
        classes().should(condition).allowEmptyShould(true).check(classes)
    }

    @Test
    fun `R6 - core는 Spring, Redis, Kafka, HTTP 라이브러리를 참조하지 않는다`() {
        noClasses().that().resideInAPackage("$root.core..")
            .should().dependOnClassesThat().resideInAnyPackage(
                "org.springframework..",
                "io.lettuce..",
                "org.apache.kafka..",
                "java.net.http..",
            )
            .allowEmptyShould(true)
            .check(classes)
    }
}
