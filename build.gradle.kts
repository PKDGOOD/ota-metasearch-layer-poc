import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.spring.boot) apply false
}

val javaVersion = libs.versions.java.get().toInt()
val springBootBom = libs.spring.boot.dependencies
val junitJupiter = libs.junit.jupiter
val junitPlatformLauncher = libs.junit.platform.launcher
val assertj = libs.assertj.core

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")

    group = "io.github.pkdgood.metasearchlayer"

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(javaVersion)
        compilerOptions {
            freeCompilerArgs.addAll("-Xjsr305=strict")
        }
    }

    dependencies {
        // Spring Boot BOM으로 라이브러리 버전을 맞춘다. Kotlin은 플러그인 버전(2.4.x)이 BOM의 관리 버전보다 높아 그쪽으로 해석된다.
        "implementation"(platform(springBootBom))
        "testImplementation"(junitJupiter)
        "testImplementation"(assertj)
        "testRuntimeOnly"(junitPlatformLauncher)
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform {
            // 느린 테스트는 -PincludeSlow를 줄 때만 돈다(CI는 main 머지 뒤와 해당 코드를 바꾼 PR에서 준다).
            if (!project.hasProperty("includeSlow")) excludeTags("slow")
        }
    }
}
