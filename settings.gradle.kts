pluginManagement {
    repositories {
        google()
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "bolus-ai-next"

include(":shared:bolus-engine")
include(":shared:meal-drafts")
include(":shared:food-catalog")
include(":shared:clinical-profile")
include(":shared:profile-unavailability")
include(":shared:dexcom-g7-payload")
include(":shared:insulin-history")
include(":shared:meal-log")
include(":shared:basal-log")
include(":shared:injection-sites")
include(":shared:supplies")
include(":shared:mfp-import")
include(":shared:meal-photo-estimate")
include(":shared:local-status")
include(":shared:scale")
include(":shared:local-backup")
include(":shared:missed-bolus")
include(":shared:hypo-rescue")
include(":shared:plate")
include(":shared:product-lookup")
include(":shared:external-sync")
include(":shared:exercise-log")
include(":android:app")
include(":android:sender-fixture")
include(":tools:shadow-replay")
