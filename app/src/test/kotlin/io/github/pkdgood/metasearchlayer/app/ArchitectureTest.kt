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
import io.github.pkdgood.metasearchlayer.app.gateway.SupplierGateway
import io.github.pkdgood.metasearchlayer.app.store.PriceStoreWriter
import io.github.pkdgood.metasearchlayer.core.supplier.SupplierAdapter
import org.junit.jupiter.api.Test

/**
 * 의존 규칙 R1 ~ R8(00 문서). 테스트 코드는 검사하지 않는다.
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
    fun `R3 - 공급사를 부르는 SupplierAdapter 메서드는 gateway만 부른다`() {
        // capabilities는 프로필에서 읽은 선언값이라 공급사로 나가지 않는다. 공급사를 부르는 메서드만 막는다
        val supplierCalls = setOf("fetchRates", "priceCheck")
        val adapterMethod = object : DescribedPredicate<JavaCall<*>>("공급사를 부르는 SupplierAdapter 메서드 호출") {
            override fun test(call: JavaCall<*>): Boolean =
                call.targetOwner.isAssignableTo(SupplierAdapter::class.java) && call.name in supplierCalls
        }
        // 어댑터 구현이 자기 메서드를 안에서 부르는 것은 공급사 호출이 아니다
        noClasses().that().resideOutsideOfPackage("$root.app.gateway..")
            .and(DescribedPredicate.not(assignableTo(SupplierAdapter::class.java)))
            .should().callMethodWhere(adapterMethod)
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `R4 - PriceStoreWriter를 참조하는 것은 store와 projector뿐이다`() {
        noClasses().that().resideOutsideOfPackages("$root.app.store..", "$root.app.projector..")
            .should().dependOnClassesThat(assignableTo(PriceStoreWriter::class.java))
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `R5 - catalog는 gateway, adapter, budget, detail, partner를 참조하지 않는다 BrowseMarker만 예외`() {
        val forbidden = DescribedPredicate.and(
            resideInAnyPackage(
                "$root.app.gateway..",
                "$root.app.adapter..",
                "$root.app.budget..",
                "$root.app.detail..",
                "$root.app.partner..",
            ),
            notNamed("BrowseMarker가 아닌 것", "$root.app.gateway.BrowseMarker"),
        )
        noClasses().that().resideInAPackage("$root.app.catalog..")
            .should().dependOnClassesThat(forbidden)
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `R5 - catalog가 listwait에서 참조할 수 있는 것은 ListWait, ListWaitOutcome, ListFilter뿐이다`() {
        val forbidden = DescribedPredicate.and(
            resideInAnyPackage("$root.app.listwait.."),
            notNamed(
                "ListWait, ListWaitOutcome, ListFilter가 아닌 것",
                "$root.app.listwait.ListWait",
                "$root.app.listwait.ListWaitOutcome",
                "$root.app.listwait.ListFilter",
            ),
        )
        noClasses().that().resideInAPackage("$root.app.catalog..")
            .should().dependOnClassesThat(forbidden)
            .allowEmptyShould(true)
            .check(classes)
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

    @Test
    fun `R7 - partner는 gateway, adapter, budget, listwait, detail을 참조하지 않는다 BrowseMarker만 예외`() {
        val forbidden = DescribedPredicate.and(
            resideInAnyPackage(
                "$root.app.gateway..",
                "$root.app.adapter..",
                "$root.app.budget..",
                "$root.app.listwait..",
                "$root.app.detail..",
            ),
            notNamed("BrowseMarker가 아닌 것", "$root.app.gateway.BrowseMarker"),
        )
        noClasses().that().resideInAPackage("$root.app.partner..")
            .should().dependOnClassesThat(forbidden)
            .allowEmptyShould(true)
            .check(classes)
    }

    @Test
    fun `R8 - 공급사를 부르는 SupplierGateway 메서드는 sync, checkout, detail, listwait만 부른다`() {
        // capabilities는 읽기 전용 선언값이라 막지 않는다
        val supplierCalls = setOf("fetchRates", "priceCheck")
        val gatewayMethod = object : DescribedPredicate<JavaCall<*>>("공급사를 부르는 SupplierGateway 메서드 호출") {
            // 값 클래스(SupplierId)를 받는 메서드는 컴파일하면 이름 뒤에 `-해시`가 붙는다
            override fun test(call: JavaCall<*>): Boolean =
                call.targetOwner.isAssignableTo(SupplierGateway::class.java) &&
                    call.name.substringBefore('-') in supplierCalls
        }
        // 구현이 자기 메서드를 안에서 부르는 것은 새 호출 경로가 아니다
        noClasses().that().resideOutsideOfPackages(
            "$root.app.sync..",
            "$root.app.checkout..",
            "$root.app.detail..",
            "$root.app.listwait..",
        )
            .and(DescribedPredicate.not(assignableTo(SupplierGateway::class.java)))
            .should().callMethodWhere(gatewayMethod)
            .allowEmptyShould(true)
            .check(classes)
    }

    /** 이름이 [allowed] 중 하나이거나 그 중첩 클래스(`$`)가 아닌 것 */
    private fun notNamed(description: String, vararg allowed: String): DescribedPredicate<JavaClass> =
        object : DescribedPredicate<JavaClass>(description) {
            override fun test(c: JavaClass): Boolean =
                allowed.none { c.name == it || c.name.startsWith("$it$") }
        }
}
