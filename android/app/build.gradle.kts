plugins {
    id("com.android.application")
}

android {
    namespace = "org.bolusai.next"
    compileSdk = 36

    defaultConfig {
        applicationId = "org.bolusai.next"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-dev"
        testInstrumentationRunner = "org.bolusai.next.ProfileIsolationTestRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        abortOnError = true
        checkTestSources = true
        informational += setOf("GradleDependency", "OldTargetApi")
        warningsAsErrors = true
    }
}

dependencies {
    implementation("androidx.activity:activity:1.13.0") {
        // This UI shell does not install baseline profiles or expose a profiling receiver.
        exclude(group = "androidx.profileinstaller", module = "profileinstaller")
    }
    implementation(project(":shared:bolus-engine"))
    implementation(project(":shared:meal-drafts"))
    implementation(project(":shared:food-catalog"))
    implementation(project(":shared:clinical-profile"))
    // ADR 0016: only the profile screen model uses the translator; verify.ps1 limits it to those files.
    implementation(project(":shared:profile-unavailability"))
    // ADR 0019: only the Dexcom reception composition and its tests use the parser; verify.ps1 limits it to those files.
    implementation(project(":shared:dexcom-g7-payload"))
    // ADR 0028: local dose ledger; the engine never depends on it, the app translates it into a DoseHistory.
    implementation(project(":shared:insulin-history"))
    // ADR 0037: local meal log; the engine never depends on it, the app translates it into a CarbHistory.
    implementation(project(":shared:meal-log"))
    // ADR 0046: local basal dose log; no engine, IOB or calculation reads it.
    implementation(project(":shared:basal-log"))
    // ADR 0050: rotation of injection sites; no engine, IOB or calculation reads it.
    implementation(project(":shared:injection-sites"))
    // ADR 0052: local stock of supplies; no engine, IOB or calculation reads it.
    implementation(project(":shared:supplies"))
    // ADR 0075: the Prozis scale protocol; a weight is never a dose or a carbohydrate amount.
    implementation(project(":shared:scale"))
    // ADR 0032: interpretation of the MyFitnessPal diary; verify.ps1 limits it to the link files.
    implementation(project(":shared:mfp-import"))
    // ADR 0062: plate photo estimate; port, prompt, adapters and settings. No engine or calculation reads it.
    implementation(project(":shared:meal-photo-estimate"))
    // ADR 0065: the local status of «Estado», the technical log and the sanitized diagnostic export.
    implementation(project(":shared:local-status"))
    // ADR 0070: local backup format and all-or-nothing restore; the app provides files and SQLite.
    implementation(project(":shared:local-backup"))
    // ADR 0086: the reminder of a meal noted without a dose; it reads the two logs and writes neither.
    implementation(project(":shared:missed-bolus"))
    // ADR 0092: the outbox planner and the contracts of the Dexcom notes and Nightscout; the app sends.
    implementation(project(":shared:external-sync"))

    testImplementation("junit:junit:4.13.2")
    // ADR 0070: real SQLite files in the JVM tests of the backup (round trip, migrations, failures). Tests only.
    testImplementation("org.xerial:sqlite-jdbc:3.54.1.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
