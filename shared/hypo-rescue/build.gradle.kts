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
            baseName = "HypoRescue"
            isStatic = true
        }
    }
    sourceSets {
        // ADR 0113: it reads the meal log as it is stored, and takes the two figures of the rule of 15 from the engine's
        // safety rules (ADR 0087), so they are written once.
        commonMain.dependencies {
            implementation(project(":shared:meal-log"))
            implementation(project(":shared:bolus-engine"))
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
