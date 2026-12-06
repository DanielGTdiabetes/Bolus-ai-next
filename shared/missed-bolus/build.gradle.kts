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
            baseName = "MissedBolus"
            isStatic = true
        }
    }
    sourceSets {
        // ADR 0086: the reminder reads the meal log and the dose ledger as they are stored; it never writes to them.
        commonMain.dependencies {
            implementation(project(":shared:meal-log"))
            implementation(project(":shared:insulin-history"))
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
