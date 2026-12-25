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

// The UI shell does not install baseline profiles: no dependency may bring the profile installer back (ADR 0094: CameraX
// pulls it in through its lifecycle libraries), so the app keeps no content provider (ADR 0017).
configurations.configureEach {
    exclude(group = "androidx.profileinstaller", module = "profileinstaller")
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
    // ADR 0094: the camera of Escanear. The photo is taken into memory (ImageCapture to an ImageProxy) and never
    // written to storage; verify.ps1 limits CameraX to the camera class and keeps the app free of content providers.
    implementation("androidx.camera:camera-camera2:1.7.0")
    implementation("androidx.camera:camera-lifecycle:1.7.0")
    implementation("androidx.camera:camera-view:1.7.0") {
        // Only PreviewView is used: no video recording, so no media3 (and its network state permission).
        exclude(group = "androidx.camera", module = "camera-video")
    }
    // ADR 0065: the local status of «Estado», the technical log and the sanitized diagnostic export.
    implementation(project(":shared:local-status"))
    // ADR 0070: local backup format and all-or-nothing restore; the app provides files and SQLite.
    implementation(project(":shared:local-backup"))
    // ADR 0086: the reminder of a meal noted without a dose; it reads the two logs and writes neither.
    implementation(project(":shared:missed-bolus"))
    // ADR 0113: the rescue of a low glucose and its reminder to look again; it reads the meal log and writes nothing.
    implementation(project(":shared:hypo-rescue"))
    implementation(project(":shared:plate"))
    // ADR 0117: the barcode of a packaged food; the module reads the answer, one transport file asks for it.
    implementation(project(":shared:product-lookup"))
    // ADR 0117: decodes the camera frames on the phone (Apache-2.0, docs/licenses). ML Kit would add a content provider.
    implementation("com.google.zxing:core:3.6.0")
    // ADR 0092: the outbox planner and the contracts of the Dexcom notes and Nightscout; the app sends.
    implementation(project(":shared:external-sync"))
    // ADR 0115: local exercise log; no engine reads it, the app only gives the low limit it raises to the alerts.
    implementation(project(":shared:exercise-log"))

    testImplementation("junit:junit:4.13.2")
    // ADR 0070: real SQLite files in the JVM tests of the backup (round trip, migrations, failures). Tests only.
    testImplementation("org.xerial:sqlite-jdbc:3.55.0.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test:core:1.7.0")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
}
