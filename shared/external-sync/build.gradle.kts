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
            baseName = "ExternalSync"
            isStatic = true
        }
    }
    sourceSets {
        // ADR 0092: the writes to Dexcom and Nightscout are derived from the dose ledger, the meal log and the dual
        // plans as they are stored; this module never writes to them. The basal log reaches it already translated
        // into [BasalEntries] by the app, so no shared module imports the basal log (ADR 0046).
        commonMain.dependencies {
            implementation(project(":shared:insulin-history"))
            implementation(project(":shared:meal-log"))
        }
        commonTest.dependencies { implementation(kotlin("test")) }
    }
}
