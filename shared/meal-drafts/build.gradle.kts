plugins {
    kotlin("multiplatform")
}

kotlin {
    jvm("androidJvm") {
        compilations.all {
            compileTaskProvider.configure {
                compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            }
        }
    }
    listOf(iosX64(), iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "MealDrafts"
            isStatic = true
        }
    }
    sourceSets {
        // ADR 0043: the foods of a meal are read with the same decimal reader as every other typed amount.
        commonMain.dependencies { implementation(project(":shared:clinical-profile")) }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
