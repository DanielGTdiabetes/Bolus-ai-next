[CmdletBinding()]
param([switch]$DeviceTests, [switch]$SkipLegacyVectors)

$ErrorActionPreference = "Stop"
Set-StrictMode -Version Latest

$repositoryRoot = Split-Path -Parent $PSScriptRoot
Push-Location $repositoryRoot

try {
    if (-not $env:ANDROID_HOME) {
        $defaultAndroidSdk = Join-Path $env:LOCALAPPDATA "Android\Sdk"
        if (Test-Path -LiteralPath $defaultAndroidSdk) {
            $env:ANDROID_HOME = $defaultAndroidSdk
        }
    }

    & .\gradlew.bat --no-daemon --stacktrace clean `
        androidJvmTest `
        allMetadataJar `
        :android:app:testDebugUnitTest `
        :tools:shadow-replay:test `
        :android:app:lintDebug `
        :android:app:assembleDebug `
        :android:app:assembleDebugAndroidTest `
        :android:app:processReleaseMainManifest `
        :android:sender-fixture:assembleDebug `
        :android:sender-fixture:lintDebug
    if ($LASTEXITCODE -ne 0) {
        throw "Gradle verification failed with exit code $LASTEXITCODE"
    }

    $debugApk = Join-Path $repositoryRoot "android\app\build\outputs\apk\debug\app-debug.apk"
    if (-not (Test-Path -LiteralPath $debugApk)) {
        throw "Android verification did not produce the debug APK"
    }

    $mergedManifest = Join-Path $repositoryRoot "android\app\build\intermediates\merged_manifest\debug\processDebugMainManifest\AndroidManifest.xml"
    if (-not (Test-Path -LiteralPath $mergedManifest)) {
        throw "Android verification did not produce the merged manifest"
    }
    $releaseManifest = Join-Path $repositoryRoot "android\app\build\intermediates\merged_manifest\release\processReleaseMainManifest\AndroidManifest.xml"
    if (-not (Test-Path -LiteralPath $releaseManifest) -or
        (Select-String -LiteralPath $releaseManifest -Pattern 'senderfixture' -Quiet)) {
        throw "Release manifest must stay isolated from fixtures"
    }
    # ADR 0032, second delivery: the Internet permission exists for the MyFitnessPal link alone. The app requests no
    # other Android permission than that one, QUERY_ALL_PACKAGES (ADR 0023) and POST_NOTIFICATIONS for the local review
    # notice of a meal read on leaving MyFitnessPal (ADR 0035), allows no cleartext traffic and declares exactly the
    # network security configuration checked below, which narrows the trust and never widens it.
    foreach ($manifest in @($mergedManifest, $releaseManifest)) {
        [xml]$permissionXml = Get-Content -Raw -LiteralPath $manifest
        $permissionNs = "http://schemas.android.com/apk/res/android"
        $androidPermissions = @($permissionXml.SelectNodes("/manifest/uses-permission") |
            ForEach-Object { $_.GetAttribute("name", $permissionNs) } |
            Where-Object { $_.StartsWith("android.permission.") } | Sort-Object)
        $permissionApplication = $permissionXml.SelectSingleNode("/manifest/application")
        # ADR 0075: the two «nearby devices» permissions of the Prozis scale, and the search declared as never used
        # for location. No location permission and no legacy Bluetooth permission is requested.
        $scanPermission = @($permissionXml.SelectNodes("/manifest/uses-permission") |
            Where-Object { $_.GetAttribute("name", $permissionNs) -ceq "android.permission.BLUETOOTH_SCAN" })
        if ($scanPermission.Count -ne 1 -or
                $scanPermission[0].GetAttribute("usesPermissionFlags", $permissionNs) -notmatch '^(neverForLocation|0x0*10000)$') {
            throw "BLUETOOTH_SCAN must be declared once and never for location (ADR 0075): $manifest"
        }
        if (($androidPermissions -join ",") -cne "android.permission.BLUETOOTH_CONNECT,android.permission.BLUETOOTH_SCAN,android.permission.CAMERA,android.permission.INTERNET,android.permission.POST_NOTIFICATIONS,android.permission.QUERY_ALL_PACKAGES,android.permission.USE_FULL_SCREEN_INTENT" -or
                $permissionApplication.GetAttribute("usesCleartextTraffic", $permissionNs) -cne "false" -or
                $permissionApplication.GetAttribute("networkSecurityConfig", $permissionNs) -cne "@xml/network_security_config") {
            throw "The app may request only INTERNET (MyFitnessPal link, ADR 0032; plate photo estimate, ADR 0062), POST_NOTIFICATIONS (its review notice, ADR 0035), BLUETOOTH_SCAN and BLUETOOTH_CONNECT (Prozis scale, ADR 0075), CAMERA (Escanear, ADR 0094), USE_FULL_SCREEN_INTENT (full-screen hypoglycaemia notice, ADR 0098) and QUERY_ALL_PACKAGES, without cleartext traffic and with the network security configuration of the link: $manifest"
        }
    }
    # ADR 0032, "Limite de red impuesto por el sistema": the request filter of the session runs in a web view callback
    # that does not see every connection. The system therefore trusts no certificate for this app except for the hosts
    # MfpHosts.resourceAllowed lets a page load. The configuration is exactly: a base that trusts nothing, one domain
    # configuration with those hosts and the system authorities, no cleartext, no user authorities, no debug override,
    # no pin and no variant that replaces it. The hosts are read from MfpHosts.kt, so both change together or not at all.
    $linkHostsText = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\mfp\MfpHosts.kt")
    $linkDomain = [regex]::Match($linkHostsText, '(?m)^\s+const val DOMAIN = "([a-z0-9.-]+)"\r?$').Groups[1].Value
    $linkChallengeHost = [regex]::Match($linkHostsText, '(?m)^\s+const val CHALLENGE_HOST = "([a-z0-9.-]+)"\r?$').Groups[1].Value
    if (-not $linkDomain -or -not $linkChallengeHost -or
            -not $linkHostsText.Contains('return host == DOMAIN || host.endsWith(".$DOMAIN") || host == CHALLENGE_HOST')) {
        throw "MfpHosts.kt must allow exactly DOMAIN, its subdomains and CHALLENGE_HOST (ADR 0032)"
    }
    # ADR 0062: the plate photo estimate adds exactly the two provider hosts, without subdomains. They are read from
    # ProviderEndpoints, the only hosts its transport sends HTTPS to.
    $photoEndpointsText = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\meal-photo-estimate\src\commonMain\kotlin\org\bolusai\mealphoto\PhotoTransport.kt")
    $photoAnthropicHost = [regex]::Match($photoEndpointsText, '(?m)^\s+const val ANTHROPIC_HOST = "([a-z0-9.-]+)"\r?$').Groups[1].Value
    $photoOpenAiHost = [regex]::Match($photoEndpointsText, '(?m)^\s+const val OPENAI_HOST = "([a-z0-9.-]+)"\r?$').Groups[1].Value
    if (-not $photoAnthropicHost -or -not $photoOpenAiHost -or
            -not $photoEndpointsText.Contains('val httpsHosts: Set<String> = setOf(ANTHROPIC_HOST, OPENAI_HOST)')) {
        throw "ProviderEndpoints must name exactly the Anthropic and OpenAI API hosts (ADR 0062)"
    }
    # ADR 0117: the barcode adds exactly one host, without subdomains, read from ProductEndpoint.
    $productEndpointText = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\product-lookup\src\commonMain\kotlin\org\bolusai\products\ProductLookup.kt")
    $productHost = [regex]::Match($productEndpointText, '(?m)^\s+const val HOST = "([a-z0-9.-]+)"\r?$').Groups[1].Value
    if ($productHost -cne "world.openfoodfacts.org") {
        throw "ProductEndpoint must name exactly the Open Food Facts host (ADR 0117)"
    }
    $securityConfigFiles = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android") -Recurse -File -Filter "network_security_config.xml" |
        Where-Object { $_.FullName -notmatch '[\\/]build[\\/]' })
    $securityConfigSource = Join-Path $repositoryRoot "android\app\src\main\res\xml\network_security_config.xml"
    if ($securityConfigFiles.Count -ne 1 -or $securityConfigFiles[0].FullName -ne $securityConfigSource) {
        throw "Only android\app\src\main\res\xml\network_security_config.xml may exist: a variant could replace the limit (ADR 0032)"
    }
    [xml]$securityConfig = Get-Content -Raw -LiteralPath $securityConfigSource
    $securityShape = @($securityConfig.SelectNodes("//*") | ForEach-Object {
            $attributes = @($_.Attributes | Sort-Object Name | ForEach-Object { "$($_.Name)=$($_.Value)" }) -join " "
            $path = @($_.SelectNodes("ancestor-or-self::*") | ForEach-Object { $_.LocalName }) -join "/"
            $text = if ($_.SelectNodes("*").Count -eq 0) { $_.InnerText.Trim() } else { "" }
            "$path [$attributes] $text".Trim()
        }) -join "`n"
    $expectedSecurityShape = @(
        "network-security-config []",
        "network-security-config/base-config [cleartextTrafficPermitted=false]",
        "network-security-config/base-config/trust-anchors []",
        "network-security-config/domain-config [cleartextTrafficPermitted=false]",
        "network-security-config/domain-config/domain [includeSubdomains=true] $linkDomain",
        "network-security-config/domain-config/domain [includeSubdomains=false] $linkChallengeHost",
        "network-security-config/domain-config/trust-anchors []",
        "network-security-config/domain-config/trust-anchors/certificates [src=system]",
        "network-security-config/domain-config [cleartextTrafficPermitted=false]",
        "network-security-config/domain-config/domain [includeSubdomains=false] $photoAnthropicHost",
        "network-security-config/domain-config/domain [includeSubdomains=false] $photoOpenAiHost",
        "network-security-config/domain-config/trust-anchors []",
        "network-security-config/domain-config/trust-anchors/certificates [src=system]",
        "network-security-config/domain-config [cleartextTrafficPermitted=false]",
        "network-security-config/domain-config/domain [includeSubdomains=false] $productHost",
        "network-security-config/domain-config/trust-anchors []",
        "network-security-config/domain-config/trust-anchors/certificates [src=system]"
    ) -join "`n"
    if ($securityShape -cne $expectedSecurityShape) {
        throw "The network security configuration must trust nothing by default and the system authorities only for the hosts of MfpHosts.kt (ADR 0032). Found:`n$securityShape"
    }
    # Overriding a certificate error would undo that limit: production code never handles one.
    # ADR 0092: the Nightscout transport is the one exception, and only to trust the authorities the system ships for
    # the address the user saved; its exact shape is checked with the rest of the external writes.
    $nightscoutTransportSource = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\externalsync\NightscoutTransport.kt"
    $certificateOverrides = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main") -Recurse -File -Include *.kt, *.java |
        Where-Object { $_.FullName -ne $nightscoutTransportSource } |
        Select-String -Pattern 'onReceivedSslError|SslErrorHandler|TrustManager|HostnameVerifier|SSLContext' -List)
    if ($certificateOverrides.Count -gt 0) {
        throw "Production code must not handle certificate errors nor build its own trust (ADR 0032): $($certificateOverrides.Path -join ', ')"
    }
    # ADR 0035: the only service is the one that notices the user leaving the MyFitnessPal app. Only the system can
    # bind to it, it receives window state changes alone and it cannot retrieve the content of any window.
    foreach ($manifest in @($mergedManifest, $releaseManifest)) {
        [xml]$serviceXml = Get-Content -Raw -LiteralPath $manifest
        $serviceNs = "http://schemas.android.com/apk/res/android"
        # ADR 0094: CameraX's metadata holder is the one other service: disabled, not exported, without intent filters,
        # holding only the Camera2 configuration. The system never starts it; CameraX reads its meta-data.
        $cameraHolders = @($serviceXml.SelectNodes("//service") |
            Where-Object { $_.GetAttribute("name", $serviceNs) -ceq "androidx.camera.core.impl.MetadataHolderService" })
        foreach ($holder in $cameraHolders) {
            $holderMeta = @($holder.SelectNodes("meta-data"))
            if ($holder.GetAttribute("enabled", $serviceNs) -cne "false" -or $holder.GetAttribute("exported", $serviceNs) -cne "false" -or
                    $holder.SelectNodes("intent-filter").Count -ne 0 -or $holder.HasAttribute("permission", $serviceNs) -or
                    $holderMeta.Count -ne 1 -or
                    $holderMeta[0].GetAttribute("value", $serviceNs) -cne 'androidx.camera.camera2.Camera2Config$DefaultProvider') {
                throw "CameraX's metadata holder must stay disabled, not exported and hold only the Camera2 configuration (ADR 0094): $manifest"
            }
        }
        if ($cameraHolders.Count -gt 1) { throw "CameraX's metadata holder must be declared once (ADR 0094): $manifest" }
        # ADR 0132: the wallpaper of the lock screen, which only the system can bind to and only the user can put.
        $wallpapers = @($serviceXml.SelectNodes("//service") |
            Where-Object { $_.GetAttribute("name", $serviceNs) -ceq "org.bolusai.next.lockscreen.GlucoseWallpaperService" })
        $wallpaperActions = @(if ($wallpapers.Count -eq 1) { $wallpapers[0].SelectNodes("intent-filter/*") | ForEach-Object { $_.GetAttribute("name", $serviceNs) } })
        $wallpaperMeta = @(if ($wallpapers.Count -eq 1) { $wallpapers[0].SelectNodes("meta-data") })
        if ($wallpapers.Count -ne 1 -or
                $wallpapers[0].GetAttribute("permission", $serviceNs) -cne "android.permission.BIND_WALLPAPER" -or
                ($wallpaperActions -join ",") -cne "android.service.wallpaper.WallpaperService" -or
                $wallpaperMeta.Count -ne 1 -or
                $wallpaperMeta[0].GetAttribute("name", $serviceNs) -cne "android.service.wallpaper" -or
                $wallpaperMeta[0].GetAttribute("resource", $serviceNs) -cne "@xml/glucose_wallpaper") {
            throw "The lock screen wallpaper must be declared once and bindable by the system alone (ADR 0132): $manifest"
        }
        $services = @($serviceXml.SelectNodes("//service") |
            Where-Object { $_.GetAttribute("name", $serviceNs) -cne "androidx.camera.core.impl.MetadataHolderService" -and
                $_.GetAttribute("name", $serviceNs) -cne "org.bolusai.next.lockscreen.GlucoseWallpaperService" })
        $service = if ($services.Count -eq 1) { $services[0] } else { $null }
        $serviceActions = @(if ($null -ne $service) { $service.SelectNodes("intent-filter/*") | ForEach-Object { $_.GetAttribute("name", $serviceNs) } })
        $serviceMeta = @(if ($null -ne $service) { $service.SelectNodes("meta-data") })
        if ($null -eq $service -or
                $service.GetAttribute("name", $serviceNs) -cne "org.bolusai.next.mfp.MfpExitWatchService" -or
                $service.GetAttribute("permission", $serviceNs) -cne "android.permission.BIND_ACCESSIBILITY_SERVICE" -or
                ($serviceActions -join ",") -cne "android.accessibilityservice.AccessibilityService" -or
                $serviceMeta.Count -ne 1 -or
                $serviceMeta[0].GetAttribute("name", $serviceNs) -cne "android.accessibilityservice" -or
                $serviceMeta[0].GetAttribute("resource", $serviceNs) -cne "@xml/mfp_exit_watch_service") {
            throw "The only other service must be the MyFitnessPal exit watch, bindable by the system alone (ADR 0035): $manifest"
        }
    }
    $exitWatchFiles = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android") -Recurse -File -Filter "mfp_exit_watch_service.xml" |
        Where-Object { $_.FullName -notmatch '[\\/]build[\\/]' })
    $exitWatchSource = Join-Path $repositoryRoot "android\app\src\main\res\xml\mfp_exit_watch_service.xml"
    if ($exitWatchFiles.Count -ne 1 -or $exitWatchFiles[0].FullName -ne $exitWatchSource) {
        throw "Only android\app\src\main\res\xml\mfp_exit_watch_service.xml may exist: a variant could widen the service (ADR 0035)"
    }
    [xml]$exitWatch = Get-Content -Raw -LiteralPath $exitWatchSource
    $exitWatchShape = @($exitWatch.DocumentElement.Attributes | Where-Object { $_.Prefix -eq "android" } |
        Sort-Object LocalName | ForEach-Object { "$($_.LocalName)=$($_.Value)" }) -join ","
    if ($exitWatch.DocumentElement.LocalName -cne "accessibility-service" -or $exitWatch.DocumentElement.SelectNodes("*").Count -ne 0 -or
            $exitWatchShape -cne "accessibilityEventTypes=typeWindowStateChanged,accessibilityFeedbackType=feedbackGeneric,canRetrieveWindowContent=false,description=@string/mfp_exit_watch_description,notificationTimeout=0") {
        throw "The MyFitnessPal exit watch may receive window state changes only and never retrieve window content (ADR 0035). Found: $exitWatchShape"
    }
    # ADR 0022 R1 and ADR 0023: the only receiver is the Dexcom one, declared disabled and exported, guarded by the
    # producer's permission (ADR 0023, part I, point 1), with a single intent filter holding only the observed action.
    # Next requests that permission and nothing else of Dexcom (I-6). Pixel I-3 on 2026-10-12 demonstrated that
    # QUERY_ALL_PACKAGES is necessary: without it Legacy and the watch were hidden. The com.dexcom. values stay
    # exactly action, receiver permission and requested permission.
    foreach ($manifest in @($mergedManifest, $releaseManifest)) {
        [xml]$manifestXml = Get-Content -Raw -LiteralPath $manifest
        $androidNs = "http://schemas.android.com/apk/res/android"
        $allReceivers = @($manifestXml.SelectNodes("//receiver"))
        # ADR 0038: the reminder of the second dose of a dual plan is the only other receiver. It takes Next's own
        # alarm and nothing else: not exported, no intent filter, no permission, never disabled by a test.
        # ADR 0051: the basal reminder is the same kind of receiver, for its own alarm and notice buttons.
        # ADR 0061: and the alarm of the morning summary. ADR 0073: and the buttons of an ISF suggestion notice.
        # ADR 0079: and the alarm of the sick-mode reminder. ADR 0086: and the alarm and dismissals of the reminder of
        # a meal noted without a dose. ADR 0118: and the alarm of the expiry notices of Suministros. ADR 0116: and the alarm of the automatic
        # copy. ADR 0113: and the alarm of the reminder after a rescue.
        $reminderNames = @("org.bolusai.next.doses.DualReminderReceiver", "org.bolusai.next.basal.BasalReminderReceiver",
            "org.bolusai.next.morning.MorningSummaryReceiver", "org.bolusai.next.suggestions.IsfSuggestionReceiver",
            "org.bolusai.next.modes.SickReminderReceiver", "org.bolusai.next.missedbolus.MissedBolusReceiver",
            "org.bolusai.next.supplies.SupplyExpiryReceiver", "org.bolusai.next.backup.AutoBackupReceiver",
            "org.bolusai.next.rescue.HypoRescueReceiver")
        foreach ($reminderName in $reminderNames) {
            $reminders = @($allReceivers | Where-Object { $_.GetAttribute("name", $androidNs) -ceq $reminderName })
            if ($reminders.Count -ne 1 -or $reminders[0].GetAttribute("exported", $androidNs) -cne "false" -or
                    $reminders[0].SelectNodes("*").Count -ne 0 -or $reminders[0].HasAttribute("permission", $androidNs)) {
                throw "The reminder receiver $reminderName must be declared once, not exported and without filters (ADR 0038, ADR 0051, ADR 0061): $manifest"
            }
        }
        # ADR 0053: the alarm and notice buttons of the glucose alerts take the same shape.
        $alertName = "org.bolusai.next.alerts.GlucoseAlertReceiver"
        $alertReceivers = @($allReceivers | Where-Object { $_.GetAttribute("name", $androidNs) -ceq $alertName })
        if ($alertReceivers.Count -ne 1 -or $alertReceivers[0].GetAttribute("exported", $androidNs) -cne "false" -or
                $alertReceivers[0].SelectNodes("*").Count -ne 0 -or $alertReceivers[0].HasAttribute("permission", $androidNs)) {
            throw "The glucose alert receiver must be declared once, not exported and without filters (ADR 0053): $manifest"
        }
        # ADR 0083: the home-screen widget. Not exported, no permission, one intent filter with only the widget update
        # the system needs to list it, and its provider description.
        $widgetName = "org.bolusai.next.widget.GlucoseWidgetProvider"
        $widgetReceivers = @($allReceivers | Where-Object { $_.GetAttribute("name", $androidNs) -ceq $widgetName })
        $widgetFilters = @(if ($widgetReceivers.Count -eq 1) { $widgetReceivers[0].SelectNodes("intent-filter") })
        $widgetFilterChildren = @(if ($widgetFilters.Count -eq 1) { $widgetFilters[0].SelectNodes("*") })
        $widgetMeta = @(if ($widgetReceivers.Count -eq 1) { $widgetReceivers[0].SelectNodes("meta-data") })
        if ($widgetReceivers.Count -ne 1 -or $widgetReceivers[0].GetAttribute("exported", $androidNs) -cne "false" -or
                $widgetReceivers[0].HasAttribute("permission", $androidNs) -or
                $widgetReceivers[0].SelectNodes("*").Count -ne 2 -or
                $widgetFilters.Count -ne 1 -or $widgetFilterChildren.Count -ne 1 -or
                $widgetFilterChildren[0].LocalName -cne "action" -or
                $widgetFilterChildren[0].GetAttribute("name", $androidNs) -cne "android.appwidget.action.APPWIDGET_UPDATE" -or
                $widgetMeta.Count -ne 1 -or
                $widgetMeta[0].GetAttribute("name", $androidNs) -cne "android.appwidget.provider") {
            throw "The glucose widget must be declared once, not exported, without a permission and with only the widget update filter (ADR 0083): $manifest"
        }
        $receivers = @($allReceivers | Where-Object { $reminderNames -cnotcontains $_.GetAttribute("name", $androidNs) -and
            $_.GetAttribute("name", $androidNs) -cne $alertName -and $_.GetAttribute("name", $androidNs) -cne $widgetName })
        $dexcomValues = @($manifestXml.SelectNodes("//@*[starts-with(., 'com.dexcom.')]"))
        $dexcomRequests = @($manifestXml.SelectNodes("/manifest/uses-permission") |
            Where-Object { $_.GetAttribute("name", $androidNs).StartsWith("com.dexcom.") })
        $queryAll = @($manifestXml.SelectNodes("//@*[. = 'android.permission.QUERY_ALL_PACKAGES']"))
        $receiver = if ($receivers.Count -eq 1) { $receivers[0] } else { $null }
        $filters = @(if ($null -ne $receiver) { $receiver.SelectNodes("intent-filter") })
        $filterChildren = @(if ($filters.Count -eq 1) { $filters[0].SelectNodes("*") })
        if ($null -eq $receiver -or
                $receiver.GetAttribute("name", $androidNs) -cne "org.bolusai.next.glucose.dexcom.DexcomG7Receiver" -or
                $receiver.GetAttribute("enabled", $androidNs) -cne "false" -or
                $receiver.GetAttribute("exported", $androidNs) -cne "true" -or
                $receiver.GetAttribute("permission", $androidNs) -cne "com.dexcom.cgm.EXTERNAL_PERMISSION" -or
                $filters.Count -ne 1 -or $filterChildren.Count -ne 1 -or
                $filterChildren[0].LocalName -cne "action" -or
                $filterChildren[0].GetAttribute("name", $androidNs) -cne "com.dexcom.cgm.EXTERNAL_BROADCAST" -or
                $dexcomRequests.Count -ne 1 -or
                $dexcomRequests[0].GetAttribute("name", $androidNs) -cne "com.dexcom.cgm.EXTERNAL_PERMISSION" -or
                $queryAll.Count -ne 1 -or
                $dexcomValues.Count -ne 3) {
            throw "The only receiver must be the disabled Dexcom receiver for the observed action, guarded by the requested Dexcom permission, with QUERY_ALL_PACKAGES justified by Pixel I-3 (ADR 0023): $manifest"
        }
    }
    foreach ($manifest in @($mergedManifest, $releaseManifest)) {
        $manifestText = Get-Content -Raw -LiteralPath $manifest
        if ($manifestText -notmatch 'android:allowBackup="false"' -or
            $manifestText -notmatch 'android:fullBackupContent="false"' -or
            $manifestText -notmatch 'android:dataExtractionRules="@xml/data_extraction_rules"') {
            throw "Local clinical data must stay excluded from Android backup and device transfer (ADR 0012)"
        }
    }
    [xml]$extractionRules = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\res\xml\data_extraction_rules.xml")
    foreach ($section in @("cloud-backup", "device-transfer")) {
        $databaseExclusions = @($extractionRules.'data-extraction-rules'.$section.exclude |
            Where-Object { $_.domain -in @("database", "device_database") -and $_.path -eq "." })
        if ($databaseExclusions.Count -ne 2) {
            throw "Database files must stay excluded from $section (ADR 0012)"
        }
    }

    # ADR 0017: the instrumentation barrier activates in Instrumentation.onCreate, after Android has instantiated the
    # Application, its component factory and the content providers of the app under test. None of them may be app
    # code. The check reads the binary manifests packaged in the very APKs installed below (the merged result of the
    # app, its dependencies and its variant), proves the test APK instruments that app with the isolating runner, and
    # first proves with synthetic APKs that each route is rejected.
    . (Join-Path $PSScriptRoot "InstrumentationIsolation.ps1")
    $androidTestApk = Join-Path $repositoryRoot "android\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk"
    $isolationRunner = "org.bolusai.next.ProfileIsolationTestRunner"
    $compileSdkMatch = Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\build.gradle.kts") -Pattern '^\s*compileSdk\s*=\s*(\d+)\s*$' |
        Select-Object -First 1
    if ($null -eq $compileSdkMatch) {
        throw "Could not read compileSdk for the instrumentation isolation self-test"
    }
    $aapt2 = Get-InstrumentationAapt2 -AndroidHome $env:ANDROID_HOME
    $androidJar = Get-InstrumentationAndroidJar -AndroidHome $env:ANDROID_HOME -CompileSdk ([int]$compileSdkMatch.Matches[0].Groups[1].Value)
    Invoke-InstrumentationIsolationSelfTest -Aapt2 $aapt2 -AndroidJar $androidJar -Runner $isolationRunner `
        -FixtureDirectory (Join-Path $PSScriptRoot "fixtures\instrumentation-isolation") |
        ForEach-Object { Write-Output "Instrumentation isolation self-test: $_" }
    $instrumentationIsolation = Assert-InstrumentationIsolation -Aapt2 $aapt2 -AppApk $debugApk -TestApk $androidTestApk -Runner $isolationRunner
    Write-Output ("Instrumentation isolation: {0} ({1}) instrumented by {2} with {3}; component factory {4}; app SHA-256 {5}; test SHA-256 {6}" -f
        $instrumentationIsolation.AppPackage, $instrumentationIsolation.AppApk, $instrumentationIsolation.TestApk,
        $instrumentationIsolation.Runner, $instrumentationIsolation.ComponentFactory, $instrumentationIsolation.AppSha256,
        $instrumentationIsolation.TestSha256)

    # ADR 0018: the observed Dexcom G7 payload parser is pure and has no consumer yet. It must not depend on the
    # engine, the profile, the meals or Android. ADR 0019 limits its consumers below.
    $dexcomParserRoot = Join-Path $repositoryRoot "shared\dexcom-g7-payload"
    $dexcomParserDependencies = @(Get-ChildItem -LiteralPath $dexcomParserRoot -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|next)|import\s+(android|java)\.|project\(' -List)
    if ($dexcomParserDependencies.Count -gt 0) {
        throw "The Dexcom G7 payload parser must stay pure and dependency-free: $($dexcomParserDependencies.Path -join ', ')"
    }
    # ADR 0019 to ADR 0023: only the Dexcom reception composition, its Bundle adapter, the observation log, the read-only
    # Diagnostico view of its counts, the receiver, the permission gate, the read-only presentation of Inicio and Bolo
    # (C1), the chart of real readings of Inicio (2026-11-28), the test calculation that may use the shown reading
    # (ADR 0024) and their tests may use the parser or the log.
    $allowedDexcomParserConsumers = @(
        "android\app\build.gradle.kts",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomPayloadExtras.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomG7Reception.kt",
        "android\app\src\test\java\org\bolusai\next\glucose\dexcom\DexcomPayloadExtrasTest.kt",
        "android\app\src\test\java\org\bolusai\next\glucose\dexcom\DexcomG7ReceptionTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\glucose\dexcom\DexcomBundleExtrasDeviceTest.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\storage\DexcomObservationSchema.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\storage\SqliteDexcomObservationStore.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\storage\DexcomG7Recorder.kt",
        "android\app\src\test\java\org\bolusai\next\glucose\dexcom\storage\DexcomG7RecorderTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\glucose\dexcom\storage\SqliteDexcomObservationStoreDeviceTest.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\storage\DexcomLogReader.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\storage\DexcomStorageGuard.kt",
        "android\app\src\androidTest\java\org\bolusai\next\glucose\dexcom\storage\DexcomLogIsolationDeviceTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\SyntheticDexcomLog.kt",
        "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt",
        "android\app\src\main\java\org\bolusai\next\ui\DexcomLogBlock.kt",
        "android\app\src\main\java\org\bolusai\next\ui\DexcomLogModel.kt",
        "android\app\src\main\java\org\bolusai\next\MainActivity.kt",
        "android\app\src\test\java\org\bolusai\next\DexcomLogBlockTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\DexcomLogDiagnosticsDeviceTest.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomG7Receiver.kt",
        "android\app\src\test\java\org\bolusai\next\glucose\dexcom\DexcomG7IntakeTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\glucose\dexcom\DexcomG7ReceiverDeviceTest.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomPermissionSetPolicy.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomPermissionIntake.kt",
        "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomPresentationReader.kt",
        "android\app\src\main\java\org\bolusai\next\ui\DexcomReadingBlock.kt",
        "android\app\src\main\java\org\bolusai\next\ui\GlucoseChartBlock.kt",
        "android\app\src\test\java\org\bolusai\next\GlucoseChartBlockTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\GlucoseChartDeviceTest.kt",
        # ADR 0046: the 24 h chart of Basal, with synthetic readings only.
        "android\app\src\test\java\org\bolusai\next\BasalScreenTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\BasalDeviceTest.kt",
        # ADR 0050 to ADR 0052: the rotation and supplies screens, with no reading at all.
        "android\app\src\androidTest\java\org\bolusai\next\RotationSuppliesDeviceTest.kt",
        # ADR 0049: the check-in starts from the latest presented reading and the nights come from the presented chart.
        "android\app\src\main\java\org\bolusai\next\ui\BasalBlock.kt",
        # ADR 0054: «Estado basal» and the 14-day history read the nights from the presented chart.
        "android\app\src\main\java\org\bolusai\next\ui\BasalStatusBlock.kt",
        "android\app\src\test\java\org\bolusai\next\BasalStatusScreenTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\BasalStatusDeviceTest.kt",
        "android\app\src\main\java\org\bolusai\next\application\TestCalculation.kt",
        "android\app\src\test\java\org\bolusai\next\glucose\dexcom\DexcomPermissionGateTest.kt",
        "android\app\src\test\java\org\bolusai\next\DexcomReadingBlockTest.kt",
        "android\app\src\test\java\org\bolusai\next\TestCalculationTest.kt",
        # ADR 0069: the pre-bolus wait is checked with synthetic presented readings, as the calculation tests are.
        "android\app\src\test\java\org\bolusai\next\PreBolusWaitTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\TestCalculationDeviceTest.kt",
        # ADR 0084: Bolo's tick ages a synthetic Dexcom reading with an injected clock.
        "android\app\src\test\java\org\bolusai\next\BolusRefreshTest.kt",
        # ADR 0087: Bolo's safety warnings read the readings of the presented chart; their tests use synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\application\BolusSafetyInputs.kt",
        "android\app\src\test\java\org\bolusai\next\BolusSafetyScreenTest.kt",
        # ADR 0053: the glucose alerts read the readings Inicio's chart reads; their tests use synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\alerts\GlucoseAlerts.kt",
        "android\app\src\test\java\org\bolusai\next\alerts\GlucoseAlertInputsTest.kt",
        # ADR 0059: «Comprobar ISF» reads the chart's readings (`GlucoseChartPresentation`), never the parser.
        "android\app\src\main\java\org\bolusai\next\application\IsfCheckInputs.kt",
        "android\app\src\test\java\org\bolusai\next\IsfCheckScreenTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\IsfCheckDeviceTest.kt",
        # ADR 0074: Autosens reads the chart's readings as «Comprobar ISF» does; its tests use synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\application\AutosensInputs.kt",
        "android\app\src\test\java\org\bolusai\next\AutosensIntegrationTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\AutosensDeviceTest.kt",
        # ADR 0061: the morning summary reads the nights from the presented chart; its tests use synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\morning\MorningSummary.kt",
        "android\app\src\test\java\org\bolusai\next\morning\MorningSummaryTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\MorningSummaryDeviceTest.kt",
        # ADR 0057: the band of usual outcomes reads the stored readings as the chart presents them; synthetic in tests.
        "android\app\src\main\java\org\bolusai\next\ui\ForecastBandBlock.kt",
        "android\app\src\test\java\org\bolusai\next\ForecastBandBlockTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\ForecastBandDeviceTest.kt",
        # ADR 0060: «Estadísticas» reads the readings of the presented chart; its tests use synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\ui\GlucoseStatsBlock.kt",
        "android\app\src\test\java\org\bolusai\next\GlucoseStatsScreenTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\GlucoseStatsDeviceTest.kt",
        # ADR 0128: «Cómo fue» of a meal reads the presented chart; its test uses synthetic charts only.
        "android\app\src\main\java\org\bolusai\next\application\MealReviewInputs.kt",
        "android\app\src\test\java\org\bolusai\next\MealReviewAppTest.kt",
        # ADR 0119: its further figures and the blocks of the day come from the same presented chart; synthetic in tests.
        "android\app\src\main\java\org\bolusai\next\ui\GlucoseStatsDetailText.kt",
        "android\app\src\main\java\org\bolusai\next\stats\DayBlockSpans.kt",
        "android\app\src\test\java\org\bolusai\next\GlucoseStatsDetailScreenTest.kt",
        # ADR 0065: «Estado» reads the same guarded summary as Diagnóstico (counts and instants) and names the log file.
        "android\app\src\main\java\org\bolusai\next\status\DexcomStatusSource.kt",
        "android\app\src\test\java\org\bolusai\next\status\DexcomStatusSourceTest.kt",
        # ADR 0070: the local backup copies dexcom-observations.db as a file, opening it read-only with its own store;
        # the tests use its schema statements with synthetic rows only.
        "android\app\src\main\java\org\bolusai\next\backup\BackupRegistry.kt",
        "android\app\src\main\java\org\bolusai\next\ui\LocalBackupBlock.kt",
        "android\app\src\test\java\org\bolusai\next\backup\LocalBackupStoresTest.kt",
        # ADR 0083: the home-screen widget composes the presentation Inicio reads; its tests use synthetic readings only.
        "android\app\src\main\java\org\bolusai\next\widget\GlucoseWidget.kt",
        "android\app\src\main\java\org\bolusai\next\widget\GlucoseWidgetBlock.kt",
        "android\app\src\test\java\org\bolusai\next\widget\GlucoseWidgetBlockTest.kt",
        # ADR 0132: the lock screen wallpaper draws the presentation Inicio reads; its tests use synthetic readings only.
        "android\app\src\main\java\org\bolusai\next\lockscreen\LockScreenGlucose.kt",
        "android\app\src\main\java\org\bolusai\next\lockscreen\LockView.kt",
        "android\app\src\main\java\org\bolusai\next\lockscreen\PushAnimation.kt",
        "android\app\src\main\java\org\bolusai\next\lockscreen\LockPainter.kt",
        "android\app\src\test\java\org\bolusai\next\lockscreen\LockViewTest.kt",
        "android\app\src\test\java\org\bolusai\next\lockscreen\PushAnimationTest.kt",
        # ADR 0090: the arrow of the presented reading on Inicio, Bolo and the widget; its test uses synthetic readings only.
        "android\app\src\test\java\org\bolusai\next\TrendRoundingAppTest.kt",
        # ADR 0092: the external writes read the stored readings, read-only, for the glucose of a Dexcom note and the
        # upload to Nightscout; the planner never sees the parser.
        "android\app\src\main\java\org\bolusai\next\externalsync\ExternalSyncSources.kt",
        # ADR 0096: the notice of «Estado basal» reads the presented readings of its three nights, as Basal does; its
        # test uses synthetic readings only.
        "android\app\src\main\java\org\bolusai\next\basal\BasalStatusNotices.kt",
        "android\app\src\test\java\org\bolusai\next\basal\BasalStatusNoticeAppTest.kt",
        "android\app\src\test\java\org\bolusai\next\basal\NightZonesAppTest.kt",
        # ADR 0096 part 2: the basal adjustment suggestion reads the same presented readings for the rise of each
        # night; its test uses synthetic readings only.
        "android\app\src\main\java\org\bolusai\next\basal\BasalAdjustmentInputs.kt",
        "android\app\src\test\java\org\bolusai\next\basal\BasalAdjustmentAppTest.kt",
        # ADR 0124: the device test of «Voy a viajar» injects "no reading" so the log of the device is never opened.
        "android\app\src\androidTest\java\org\bolusai\next\BasalTripDeviceTest.kt",
        # ADR 0126: the tour that pictures every screen injects synthetic readings, so the log of the device is never opened.
        "android\app\src\androidTest\java\org\bolusai\next\ScreenTourDeviceTest.kt",
        # ADR 0131: the space card only adds up the size of the log file, by its name, and never opens it; its test writes
        # empty bytes, and the five-year test fills a synthetic file of its own.
        "android\app\src\main\java\org\bolusai\next\status\StorageUse.kt",
        "android\app\src\test\java\org\bolusai\next\StorageUseTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\FiveYearsDeviceTest.kt"
    ) | ForEach-Object { Join-Path $repositoryRoot $_ }
    $dexcomParserConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android"), (Join-Path $repositoryRoot "shared") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' -and -not $_.FullName.StartsWith($dexcomParserRoot + [IO.Path]::DirectorySeparatorChar) } |
        Select-String -Pattern 'dexcom-g7-payload|org\.bolusai\.dexcomg7|DexcomG7Reception|DexcomPayloadExtras|readDexcomPayload|BundleExtrasView|DexcomObservation|DexcomG7Recorder|dexcom-observations' -List |
        Where-Object { $allowedDexcomParserConsumers -notcontains $_.Path })
    if ($dexcomParserConsumers.Count -gt 0) {
        throw "Only the Dexcom reception and observation files of ADR 0019 to ADR 0022 may use the parser or that composition: $($dexcomParserConsumers.Path -join ', ')"
    }
    # ADR 0022, R6: production keeps the Pending policy. No approved anchors, no other policy source and no subclass of
    # the receiver exist in production code; only instrumentation subclasses it or observes its receipts.
    $receiverSource = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomG7Receiver.kt"
    if (-not (Select-String -LiteralPath $receiverSource -SimpleMatch -Quiet -Pattern 'val policy: DexcomSenderTrustPolicy = DexcomSenderTrustPolicy.Pending')) {
        throw "The production Dexcom receiver policy must stay Pending (ADR 0022, R6)"
    }
    $productionTrust = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main") -Recurse -File -Include *.kt, *.java |
        Select-String -Pattern 'DexcomSenderTrustPolicy\.Approved\(|:\s*DexcomG7Receiver\(|DexcomG7Receiver\.receipts\s*=' -List)
    if ($productionTrust.Count -gt 0) {
        throw "Production code must not approve Dexcom senders, subclass the receiver or observe its receipts (ADR 0022, R6): $($productionTrust.Path -join ', ')"
    }

    # ADR 0023, I-5 (a): the approved anchors live in production code and must equal the table of the accepted ADR.
    $anchorSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomPermissionSetPolicy.kt")
    $anchorAdr = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "docs\adr\0023-dexcom-existing-transport-trust.md")
    $approvedAnchors = @(
        'com.dexcom.cgm.EXTERNAL_PERMISSION',
        'com.dexcom.g7',
        'org.bolusai.companion',
        'com.wtachtsugar',
        'd30e0d3f08b70cedbc0804c96f2ec4599f243b5e149ef73a601757ad94c74145',
        '1d1f25bf2aadfd82956610084f3acbf06bb69225b0c4fb031df8eae24f4f6a8d'
    )
    foreach ($anchor in $approvedAnchors) {
        if (-not $anchorSource.Contains($anchor) -or -not $anchorAdr.Contains($anchor)) {
            throw "Approved anchor missing from production code or ADR 0023: $anchor"
        }
    }
    if (-not $anchorSource.Contains('const val POLICY_VERSION = "adr0023-i2b-2026-12-21"') -or
            -not $anchorAdr.Contains('adr0023-i2b-2026-12-21') -or
            $anchorSource -notmatch 'ApprovedMember\("com\.dexcom\.g7", exactVersionCode = 17825L' -or
            $anchorAdr -notmatch '\| 10481 \| 17825 \|' -or
            ([regex]::Matches($anchorSource, 'exactVersionCode = null')).Count -ne 2 -or
            ([regex]::Matches($anchorSource, 'ApprovedMember\("')).Count -ne 3) {
        throw "Anchors must keep the exact Dexcom version and only package and signers for Legacy and the watch (ADR 0023, I-2 b)"
    }
    # ADR 0023, plan step 6: the clinical boundary still has no glucose. ReadOverview, the local source port and the
    # engine never read the log or its presentation; the engine receives glucose only through an explicit request.
    foreach ($boundary in @("android\app\src\main\java\org\bolusai\next\application\ReadOverview.kt",
            "android\app\src\main\java\org\bolusai\next\glucose\LocalGlucoseSourcePort.kt")) {
        if (Select-String -LiteralPath (Join-Path $repositoryRoot $boundary) -Pattern 'org\.bolusai\.dexcomg7|readDexcomPresentation|LatestReadingPresentation|candidate' -Quiet) {
            throw "The clinical glucose boundary must not read the Dexcom log, its presentation or the test engine (ADR 0023): $boundary"
        }
    }
    $engineDexcom = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine\src\commonMain") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(dexcomg7|meals|next)|import\s+(android|java)\.' -List)
    if ($engineDexcom.Count -gt 0) {
        throw "The bolus engine must stay pure: no Dexcom, meals, Android or JVM imports: $($engineDexcom.Path -join ', ')"
    }
    # ADR 0024 and ADR 0026: every engine result is a test result. Both result types keep usableForTreatment false and
    # both rule sets keep their validation pending; promoting either requires approval and a change here.
    foreach ($engineResult in @(
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\candidate\CandidateEngine.kt"; Rules = "CandidateRuleSet" },
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\iob\CandidateIob.kt"; Rules = "CandidateIobRules" },
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\cob\CandidateCob.kt"; Rules = "CandidateCobRules" },
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\alerts\CandidateGlucoseAlerts.kt"; Rules = "CandidateGlucoseAlertRules" },
            # ADR 0122: what an answered notice silences, and until when, is a candidate rule too.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\alerts\AlertEvents.kt"; Rules = "AlertEventRules" },
            # ADR 0057: the band and the bench are informative and enter no dose.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\forecast\GlucoseOutcomes.kt"; Rules = "GlucoseOutcomeRules" },
            # ADR 0063: the formula candidates are measured, never drawn, and enter no dose.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\forecast\FormulaCandidates.kt"; Rules = "FormulaCandidateRules" },
            # ADR 0076: the trend line is informative, fitted to the stored readings, and enters no dose.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\forecast\GlucoseTrend.kt"; Rules = "GlucoseTrendRules" },
            # ADR 0093: the path of the last meal on the trend line is informative and enters no dose.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\forecast\MealPath.kt"; Rules = "MealPathRules" },
            # ADR 0064: what a meal already has covered is a candidate rule too.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\coverage\CandidateMealCoverage.kt"; Rules = "CandidateMealCoverageRules" },
            # ADR 0071: local Autosens, dynamic ISF by TDD and their hybrid combination are candidate rules.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\autosens\LocalAutosens.kt"; Rules = "LocalAutosensRules" },
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\autosens\DynamicIsf.kt"; Rules = "DynamicIsfRules" },
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\autosens\HybridAutosens.kt"; Rules = "HybridAutosensRules" },
            # ADR 0087: Bolo's safety warnings are warnings only and enter no dose.
            @{ Path = "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\safety\BolusSafetyWarnings.kt"; Rules = "BolusSafetyRules" })) {
        $engineResultSource = Join-Path $repositoryRoot $engineResult.Path
        if (-not (Select-String -LiteralPath $engineResultSource -SimpleMatch -Quiet -Pattern 'public val usableForTreatment: Boolean get() = false') -or
                -not (Select-String -LiteralPath $engineResultSource -SimpleMatch -Quiet -Pattern 'public const val VALIDATION: String = "pending"') -or
                -not (Select-String -LiteralPath $engineResultSource -SimpleMatch -Quiet -Pattern "public object $($engineResult.Rules)")) {
            throw "Engine results must stay non-therapeutic with validation pending (ADR 0024, ADR 0026): $($engineResult.Path)"
        }
    }
    # ADR 0027: the profile declares the curve with its own enum because it must not depend on the engine. Both lists
    # must name the same curves with the same use of the peak, in the same order, so a declared curve always maps.
    $curvePattern = '(?m)^\s+[A-Z]+\("([a-z]+)", (true|false)\),'
    $engineCurves = @([regex]::Matches((Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\iob\IobInputs.kt")), $curvePattern) |
        ForEach-Object { "$($_.Groups[1].Value):$($_.Groups[2].Value)" })
    $profileCurveSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\clinical-profile\src\commonMain\kotlin\org\bolusai\profile\ProfileContent.kt")
    $profileCurveBody = [regex]::Match($profileCurveSource, '(?s)enum class InsulinCurveCode.*?\n\s+;\n').Value
    $profileCurves = @([regex]::Matches($profileCurveBody, $curvePattern) | ForEach-Object { "$($_.Groups[1].Value):$($_.Groups[2].Value)" })
    if ($engineCurves.Count -eq 0 -or (($engineCurves -join ",") -cne ($profileCurves -join ","))) {
        throw "Profile and engine insulin curves differ (ADR 0027): engine [$($engineCurves -join ', ')], profile [$($profileCurves -join ', ')]"
    }
    # ADR 0048: the same for the Warsaw strategy, so a declared strategy always maps to the engine's.
    $strategyPattern = '(?m)^\s+[A-Z]+\("([a-z]+)"\),'
    $engineInputs = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\candidate\CandidateInputs.kt")
    $engineStrategies = @([regex]::Matches([regex]::Match($engineInputs, '(?s)enum class WarsawStrategy\(.*?\n\}').Value, $strategyPattern) |
        ForEach-Object { $_.Groups[1].Value })
    $profileStrategies = @([regex]::Matches([regex]::Match($profileCurveSource, '(?s)enum class WarsawStrategyCode.*?\n\s+;\n').Value, $strategyPattern) |
        ForEach-Object { $_.Groups[1].Value })
    if ($engineStrategies.Count -eq 0 -or (($engineStrategies -join ",") -cne ($profileStrategies -join ","))) {
        throw "Profile and engine Warsaw strategies differ (ADR 0048): engine [$($engineStrategies -join ', ')], profile [$($profileStrategies -join ', ')]"
    }
    # ADR 0026, section 5, and ADR 0028: on Android the candidate IOB is called only by the test calculation, which
    # feeds it the local dose ledger, by its screen, which shows the breakdown, and by their JVM tests. ADR 0036: the
    # summary of Inicio only reads the result that the test calculation computed; it never calls the engine.
    $iobAllowed = @("android\app\src\main\java\org\bolusai\next\application\TestCalculation.kt",
        "android\app\src\main\java\org\bolusai\next\ui\ActivityBlock.kt",
        "android\app\src\main\java\org\bolusai\next\application\CalculationAudit.kt",
        "android\app\src\main\java\org\bolusai\next\ui\TestCalculationScreen.kt",
        "android\app\src\test\java\org\bolusai\next\TestCalculationTest.kt",
        "android\app\src\test\java\org\bolusai\next\DoseHistoryCalculationTest.kt") |
        ForEach-Object { Join-Path $repositoryRoot $_ }
    $iobConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android") -Recurse -File |
        Where-Object { $_.FullName -notin $iobAllowed -and $_.FullName -notmatch '[\\/]build[\\/]' -and
            $_.Extension -in @(".kt", ".kts", ".java") } |
        Select-String -Pattern 'org\.bolusai\.engine\.iob|CandidateIob' -List)
    if ($iobConsumers.Count -gt 0) {
        throw "Only the test calculation may call the candidate IOB (ADR 0026, ADR 0028): $($iobConsumers.Path -join ', ')"
    }
    # ADR 0028: the dose ledger module is self-contained and the engine never depends on it; the Android test
    # calculation translates the ledger into an explicit DoseHistory. Entries stay local notes without authority.
    $ledgerReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\insulin-history") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|dexcomg7|next)|^import (android|java)\.' -List)
    if ($ledgerReferences.Count -gt 0) {
        throw "The dose ledger module must stay self-contained (ADR 0028): $($ledgerReferences.Path -join ', ')"
    }
    $engineLedger = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'insulin-history|org\.bolusai\.insulin' -List)
    if ($engineLedger.Count -gt 0) {
        throw "The bolus engine must not depend on the dose ledger (ADR 0028): $($engineLedger.Path -join ', ')"
    }
    $ledgerSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\doses\SqliteDoseLedger.kt")
    if ($ledgerSource -notmatch "status = 'local_note_not_treatment_authority'" -or
        $ledgerSource -notmatch 'dose_events_immutable_update' -or $ledgerSource -notmatch 'dose_events_immutable_delete') {
        throw "The dose ledger must stay append-only and without treatment authority (ADR 0028)"
    }
    $doseNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\doses"),
            (Join-Path $repositoryRoot "shared\insulin-history\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast' -List)
    if ($doseNetwork.Count -gt 0) {
        throw "The dose ledger must not send or synchronise anything (ADR 0028): $($doseNetwork.Path -join ', ')"
    }
    # ADR 0037: the meal log module is self-contained and the engine never depends on it; the app translates the log
    # into an explicit CarbHistory. Entries stay local notes without authority, append-only, never sent anywhere.
    $mealLogReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\meal-log") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|dexcomg7|insulin|next)|^import (android|java)\.' -List)
    if ($mealLogReferences.Count -gt 0) {
        throw "The meal log module must stay self-contained (ADR 0037): $($mealLogReferences.Path -join ', ')"
    }
    $engineMealLog = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'meal-log|org\.bolusai\.meallog' -List)
    if ($engineMealLog.Count -gt 0) {
        throw "The bolus engine must not depend on the meal log (ADR 0037): $($engineMealLog.Path -join ', ')"
    }
    $mealLogSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\meallog\SqliteMealLog.kt")
    if ($mealLogSource -notmatch "status = 'local_note_not_treatment_authority'" -or
        $mealLogSource -notmatch 'meal_events_immutable_update' -or $mealLogSource -notmatch 'meal_events_immutable_delete') {
        throw "The meal log must stay append-only and without treatment authority (ADR 0037)"
    }
    $mealLogNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\meallog"),
            (Join-Path $repositoryRoot "shared\meal-log\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast' -List)
    if ($mealLogNetwork.Count -gt 0) {
        throw "The meal log must not send or synchronise anything (ADR 0037): $($mealLogNetwork.Path -join ', ')"
    }
    # ADR 0046: the basal log module is self-contained; no other shared module and no calculation use case reads it.
    # Entries stay local notes without authority, append-only, never sent anywhere.
    $basalReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\basal-log") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|meallog|dexcomg7|insulin|next)|^import (android|java)\.' -List)
    if ($basalReferences.Count -gt 0) {
        throw "The basal log module must stay self-contained (ADR 0046): $($basalReferences.Path -join ', ')"
    }
    # ADR 0074: the dynamic ISF counts the basal doses in the TDD, as Legacy does; only AutosensInputs reads the log,
    # and only with Autosens on. The bolus formula itself never sees a basal entry.
    $basalConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' -and $_.FullName -notmatch '\\shared\\basal-log\\' } |
        Select-String -Pattern 'basal-log|org\.bolusai\.basal' -List) +
        @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\application") -Recurse -File |
        Where-Object { $_.Name -ne 'AutosensInputs.kt' } |
        Select-String -Pattern 'org\.bolusai\.basal' -List)
    if ($basalConsumers.Count -gt 0) {
        throw "No shared module or calculation use case may read the basal log (ADR 0046): $($basalConsumers.Path -join ', ')"
    }
    $basalSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\basal\SqliteBasalLog.kt")
    if ($basalSource -notmatch "status = 'local_note_not_treatment_authority'" -or
        $basalSource -notmatch 'basal_events_immutable_update' -or $basalSource -notmatch 'basal_events_immutable_delete') {
        throw "The basal log must stay append-only and without treatment authority (ADR 0046)"
    }
    $basalNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\basal"),
            (Join-Path $repositoryRoot "shared\basal-log\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast' -List)
    if ($basalNetwork.Count -gt 0) {
        throw "The basal log must not send or synchronise anything (ADR 0046): $($basalNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'BasalStorageGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the basal log barrier (ADR 0046)"
    }
    # ADR 0050 and ADR 0052: the injection sites and the supplies are self-contained local notes, append-only, read by
    # no calculation and never sent anywhere. ADR 0051: the basal reminder keeps its settings locally and sends nothing.
    # ADR 0115: the exercise log is one more local note; only the glucose alerts read it, never a calculation.
    foreach ($local in @(
            @{ Module = "exercise-log"; Package = "exercise"; Pattern = "exercise-log|org\.bolusai\.exercise"; Source = "exercise\SqliteExerciseLog.kt"; Status = "local_note_not_treatment_authority"; Table = "exercise_events"; Guard = "ExerciseStorageGuard"; Adr = "ADR 0115" },
            @{ Module = "injection-sites"; Package = "injection"; Pattern = "injection-sites|org\.bolusai\.injection"; Source = "injection\SqliteInjectionSiteLog.kt"; Status = "local_note_not_treatment_authority"; Table = "site_events"; Guard = "InjectionSiteStorageGuard"; Adr = "ADR 0050" },
            @{ Module = "supplies"; Package = "supplies"; Pattern = "shared:supplies|org\.bolusai\.supplies"; Source = "supplies\SqliteSupplyStore.kt"; Status = "local_inventory_not_clinical"; Table = "supply_events"; Guard = "SupplyStorageGuard"; Adr = "ADR 0052" })) {
        $references = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\$($local.Module)") -Recurse -File |
            Where-Object { $_.FullName -notmatch '\\build\\' } |
            Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|meallog|dexcomg7|insulin|basal|next)|^import (android|java)\.' -List)
        if ($references.Count -gt 0) {
            throw "The $($local.Module) module must stay self-contained ($($local.Adr)): $($references.Path -join ', ')"
        }
        $consumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared") -Recurse -File |
            Where-Object { $_.FullName -notmatch '\\build\\' -and $_.FullName -notmatch "\\shared\\$($local.Module)\\" } |
            Select-String -Pattern $local.Pattern -List) +
            @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\application") -Recurse -File |
            Select-String -Pattern $local.Pattern -List)
        if ($consumers.Count -gt 0) {
            throw "No shared module or calculation use case may read the $($local.Module) module ($($local.Adr)): $($consumers.Path -join ', ')"
        }
        $source = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\$($local.Source)")
        if ($source -notmatch [regex]::Escape("status = '$($local.Status)'") -or
                $source -notmatch "$($local.Table)_immutable_update" -or $source -notmatch "$($local.Table)_immutable_delete") {
            throw "The $($local.Module) store must stay append-only and without clinical authority ($($local.Adr))"
        }
        $network = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\$($local.Package)"),
                (Join-Path $repositoryRoot "shared\$($local.Module)\src\commonMain") -Recurse -File |
            Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast' -List)
        if ($network.Count -gt 0) {
            throw "The $($local.Module) store must not send or synchronise anything ($($local.Adr)): $($network.Path -join ', ')"
        }
        if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
                -Pattern "$($local.Guard).activateForInstrumentation()")) {
            throw "The instrumentation runner must activate the $($local.Module) barrier ($($local.Adr))"
        }
    }
    # ADR 0118: what expires is a second append-only table, its notices use an inexact alarm and nothing of Bolo reads it.
    $supplySource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\supplies\SqliteSupplyStore.kt")
    if ($supplySource -notmatch 'supply_expiry_events_immutable_update' -or $supplySource -notmatch 'supply_expiry_events_immutable_delete') {
        throw "What expires in the supplies must stay append-only (ADR 0118)"
    }
    $supplyAlarms = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\supplies") -Recurse -File |
        Select-String -Pattern 'setExact|setAlarmClock|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM|org\.bolusai\.(engine|insulin|basal)\b' -List)
    if ($supplyAlarms.Count -gt 0) {
        throw "The supplies must use an inexact local alarm and know no dose nor calculation (ADR 0118): $($supplyAlarms.Path -join ', ')"
    }
    $supplyExpiryReaders = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java") -Recurse -File |
        Select-String -Pattern 'ExpiryState|ExpiryItem|ExpiryDeclaration|SupplyExpiry|\.expiry\b' -List |
        Where-Object { @("SqliteSupplyStore.kt", "SupplyExpiryNotices.kt", "SupplyBlock.kt", "SupplyExpiryBlock.kt",
            "AndroidStatusProviders.kt", "MainActivity.kt", "DexcomG7Receiver.kt") -cnotcontains (Split-Path -Leaf $_.Path) })
    # The Dexcom receiver only wakes the notices: it reads nothing of what expires.
    $supplyExpiryReaders += @(Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\glucose\dexcom\DexcomG7Receiver.kt") `
            -Pattern 'ExpiryState|ExpiryItem|ExpiryDeclaration|SupplyExpiry|\.expiry\b' |
        Where-Object { $_.Line.Trim() -cne 'org.bolusai.next.supplies.SupplyExpiryNotices.checkOnReading(application)' })
    if ($supplyExpiryReaders.Count -gt 0) {
        throw "Only Suministros, its notices and Estado may read what expires; it never reaches Bolo (ADR 0118): $($supplyExpiryReaders.Path -join ', ')"
    }
    # ADR 0121: «Mi plato» is a local, append-only note. The engine never sees it: it reaches Bolo as a meal. Its closing
    # is written before the dose, and the store is in the instrumentation barrier.
    $plateImports = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\plate\src") -Recurse -File |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meallog|dexcomg7|insulin|basal|next)|^import (android|java)\.' -List)
    $plateConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' -and $_.FullName -notmatch '\\shared\\plate\\' } |
        Select-String -Pattern 'shared:plate|org\.bolusai\.plate' -List)
    if ($plateImports.Count -gt 0 -or $plateConsumers.Count -gt 0) {
        throw "The plate module depends only on the meals and no shared module reads it (ADR 0121): $(@($plateImports.Path) + @($plateConsumers.Path) -join ', ')"
    }
    $plateSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\plate\SqlitePlateStore.kt")
    if ($plateSource -notmatch "status = 'local_note_not_treatment_authority'" -or
        $plateSource -notmatch 'plate_events_immutable_update' -or $plateSource -notmatch 'plate_events_immutable_delete') {
        throw "The plate must stay append-only and without treatment authority (ADR 0121)"
    }
    $plateNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\plate"),
            (Join-Path $repositoryRoot "shared\plate\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast' -List)
    if ($plateNetwork.Count -gt 0) {
        throw "The plate must not send or synchronise anything (ADR 0121): $($plateNetwork.Path -join ', ')"
    }
    $plateActivity = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\MainActivity.kt")
    if ($plateActivity -notmatch '(?s)plate\.dosing\(it, open\.id, ofPlate\).{0,120}doseHistory\.log\.noteDose\(') {
        throw "A dose of the plate must close it before being noted, so its food is never offered again (ADR 0121)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'PlateStorageGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the plate barrier (ADR 0121)"
    }
    $reminderNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\basal\BasalReminder.kt"),
            (Join-Path $repositoryRoot "shared\basal-log\src\commonMain\kotlin\org\bolusai\basal\BasalReminder.kt") |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM' -List)
    if ($reminderNetwork.Count -gt 0) {
        throw "The basal reminder must use an inexact local alarm and send nothing (ADR 0051): $($reminderNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'BasalReminderGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the basal reminder barrier (ADR 0051)"
    }
    # ADR 0079: the temporary modes and the sick-mode reminder stay on the phone and closed to instrumentation.
    $modeNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\modes") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM' -List)
    if ($modeNetwork.Count -gt 0) {
        throw "The temporary modes must use an inexact local alarm and send nothing (ADR 0079): $($modeNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'TemporaryModeGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the temporary modes barrier (ADR 0079)"
    }
    # ADR 0086: the reminder of a meal noted without a dose stays on the phone, uses an inexact alarm, never writes to
    # the logs it reads, never names a dose amount in its notice and is closed to instrumentation.
    $missedBolusSources = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\missedbolus"),
            (Join-Path $repositoryRoot "shared\missed-bolus\src\commonMain") -Recurse -File)
    $missedBolusNetwork = @($missedBolusSources |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM|\.append\(|noteDose|noteMeal|unitsText' -List)
    if ($missedBolusNetwork.Count -gt 0) {
        throw "The missed-bolus reminder must use an inexact local alarm, send nothing, write to no log and name no dose (ADR 0086): $($missedBolusNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'MissedBolusGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the missed-bolus reminder barrier (ADR 0086)"
    }
    # ADR 0120: the notice of another time zone stays on the phone, sets no alarm, declares no receiver of its own, never
    # reads the settings (it takes what MainActivity holds in memory) and is closed to instrumentation. The difference is
    # only shown: neither the calculation nor its adapters know it.
    $zoneSources = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\zone") -Recurse -File)
    $zoneReach = @($zoneSources |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|AlarmManager|BroadcastReceiver|profileRepository|ClinicalProfileRepository|ClinicalProfiles|readRecord|readState' -List)
    if ($zoneSources.Count -eq 0 -or $zoneReach.Count -gt 0) {
        throw "The time zone notice must send nothing, set no alarm and read no settings (ADR 0120): $($zoneReach.Path -join ', ')"
    }
    $zoneConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\application"),
            (Join-Path $repositoryRoot "shared\bolus-engine\src\commonMain") -Recurse -File |
        Select-String -Pattern 'org\.bolusai\.next\.zone|CompareZones|ZoneComparison|PhoneZone' -List)
    if ($zoneConsumers.Count -gt 0) {
        throw "The time zone of the phone must never enter a calculation (ADR 0120): $($zoneConsumers.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'ZoneNoticeGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the time zone notice barrier (ADR 0120)"
    }
    # ADR 0116: the automatic copy. Next opens no connection for it and has no provider nor storage permission: it only
    # writes the document the person chose, through one class that instrumentation can never build. The alarm is inexact,
    # the rules are pure and nothing of a copy or of its document reaches a log.
    $autoBackupRoot = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\backup"
    $autoBackupPlace = Join-Path $autoBackupRoot "SystemAutoBackupPlace.kt"
    $backupNetwork = @(Get-ChildItem -LiteralPath $autoBackupRoot, (Join-Path $repositoryRoot "shared\local-backup\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|ktor|Socket\b|WebView|DownloadManager|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM|Log\.[vdiwe]\(|println' -List)
    if ($backupNetwork.Count -gt 0) {
        throw "The local copies must open no connection, use an inexact alarm and log nothing (ADR 0116): $($backupNetwork.Path -join ', ')"
    }
    $backupPure = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\local-backup\src\commonMain") -Recurse -File |
        Select-String -Pattern '^import (android|androidx|java|javax|platform)\.|org\.bolusai\.(engine|profile|next)|currentTimeMillis|Clock\.System' -List)
    if ($backupPure.Count -gt 0) {
        throw "The rules of the copies must stay pure, without platform or clock of their own (ADR 0116): $($backupPure.Path -join ', ')"
    }
    $backupResolvers = @(Get-ChildItem -LiteralPath $autoBackupRoot -Recurse -File |
        Where-Object { $_.FullName -ne $autoBackupPlace } | Select-String -Pattern 'ContentResolver|contentResolver|PersistableUriPermission' -List)
    if ($backupResolvers.Count -gt 0 -or
            -not (Select-String -LiteralPath $autoBackupPlace -SimpleMatch -Quiet -Pattern 'init { check(!LocalBackupGuard.active) { LocalBackupGuard.REAL_STORES_DENIED } }') -or
            -not (Select-String -LiteralPath (Join-Path $autoBackupRoot "AutoBackups.kt") -SimpleMatch -Quiet -Pattern 'portsFactory?.invoke(app) ?: if (LocalBackupGuard.active) return null else real(app)') -or
            -not (Select-String -LiteralPath (Join-Path $repositoryRoot "shared\local-backup\src\commonMain\kotlin\org\bolusai\backup\AutoBackupState.kt") -SimpleMatch -Quiet -Pattern 'val enabled: Boolean = false')) {
        throw "Only SystemAutoBackupPlace may reach the chosen document, never under instrumentation, and the automatic copy is off by default (ADR 0116): $($backupResolvers.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'LocalBackupGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the backup barrier (ADR 0070, ADR 0116)"
    }
    # ADR 0113: a rescue notes only its carbohydrates in the meal log. Its reminder stays on the phone, uses an inexact
    # alarm, never notes a dose and is closed to instrumentation; its form is opened by Next alone. Its shared module
    # reads the meal log and takes the figures of the rule of 15 from the engine, and nothing else.
    $rescueAndroid = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\rescue") -Recurse -File)
    $rescueShared = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\hypo-rescue\src\commonMain") -Recurse -File)
    $rescueNetwork = @(($rescueAndroid + $rescueShared) |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM|\.append\(|noteDose|noteMeal\(|doseLedger|unitsText' -List)
    if ($rescueNetwork.Count -gt 0) {
        throw "The rescue must use an inexact local alarm, send nothing itself and know no dose (ADR 0113): $($rescueNetwork.Path -join ', ')"
    }
    $rescueReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\hypo-rescue") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(profile|meals|dexcomg7|insulin|basal|supplies|injection|mfp|externalsync|next)|org\.bolusai\.engine\.(?!safety\.BolusSafetyRules)|^import (android|java)\.' -List)
    if ($rescueReferences.Count -gt 0) {
        throw "The rescue module may only read the meal log and the figures of the rule of 15 (ADR 0113): $($rescueReferences.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'HypoRescueGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the rescue reminder barrier (ADR 0113)"
    }
    $rescueActivities = @(([xml](Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\AndroidManifest.xml"))).SelectNodes("//activity") |
        Where-Object { $_.GetAttribute("name", "http://schemas.android.com/apk/res/android") -ceq ".rescue.RescueActivity" })
    if ($rescueActivities.Count -ne 1 -or $rescueActivities[0].SelectNodes("*").Count -ne 0 -or
            $rescueActivities[0].GetAttribute("exported", "http://schemas.android.com/apk/res/android") -cne "false") {
        throw "The rescue form must be declared once, not exported and without filters (ADR 0113)"
    }
    # A rescue never waits for a dose: Bolo's waiting meals and its hint of an addition never read the meal log.
    $rescueInBolus = @(@("PendingImportedMeals.kt", "MealAdditionHint.kt") |
        ForEach-Object { Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\application\$_" } |
        ForEach-Object { Select-String -LiteralPath $_ -Pattern 'org\.bolusai\.meallog|MealLogRead' -List })
    if ($rescueInBolus.Count -gt 0) {
        throw "Bolo must not offer an entry of the meal log as a meal waiting for a dose nor as an addition (ADR 0113): $($rescueInBolus.Path -join ', ')"
    }
    # ADR 0123: the record of the zones of the phone is append-only and closed to instrumentation, and the functions that
    # read past nights take it only through PhoneZones.observe, which notes the zone of now before reading.
    $phoneZoneSource = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\zone\PhoneZones.kt")
    if ($phoneZoneSource -notmatch 'zone_stays_immutable_update' -or $phoneZoneSource -notmatch 'zone_stays_immutable_delete') {
        throw "The record of the zones of the phone must stay append-only (ADR 0123)"
    }
    $phoneZoneReaders = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next") -Recurse -File |
        Where-Object { $_.Name -notin @('PhoneZones.kt', 'BackupRegistry.kt') } |
        Select-String -Pattern 'SqlitePhoneZoneStore\(|PhoneZones\.store\(' -List)
    if ($phoneZoneReaders.Count -gt 0) {
        throw "The zones of the phone are read only through PhoneZones.observe (ADR 0123): $($phoneZoneReaders.Path -join ', ')"
    }
    foreach ($nightReader in @("basal\BasalStatusNotices.kt", "MainActivity.kt")) {
        if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\$nightReader") -SimpleMatch -Quiet `
                -Pattern 'PhoneZones.observe(')) {
            throw "The nights of the basal must be evaluated after noting the zone of the phone (ADR 0123): $nightReader"
        }
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'PhoneZoneGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the barrier of the zones of the phone (ADR 0123)"
    }
    # ADR 0124: «Voy a viajar» only shows a calculation. It sends nothing, sets no alarm, notes no dose and is closed to
    # instrumentation; besides Basal only the text of the basal reminder and of the time zone notice know the trip, never a
    # calculation nor a suggestion.
    $tripRule = Get-Content -Raw -LiteralPath (Join-Path $repositoryRoot "shared\basal-log\src\commonMain\kotlin\org\bolusai\basal\BasalTrip.kt")
    if ($tripRule -notmatch 'const val USABLE_FOR_TREATMENT: Boolean = false') {
        throw "The basal of a trip must stay a candidate rule (ADR 0124)"
    }
    $tripFiles = @('BasalTrips.kt', 'BasalTripEditing.kt', 'BasalTripText.kt', 'TripCities.kt', 'BasalTripBlock.kt')
    $appSources = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next") -Recurse -File)
    $tripSources = @($appSources | Where-Object { $_.Name -in $tripFiles })
    $tripReach = @($tripSources |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|ContentResolver|sendBroadcast|AlarmManager|BroadcastReceiver|SqliteBasalLog|BasalLogRepository|\.append\(' -List)
    if ($tripSources.Count -ne $tripFiles.Count -or $tripReach.Count -gt 0) {
        throw "The basal of a trip must send nothing, set no alarm and note no dose (ADR 0124): $($tripReach.Path -join ', ')"
    }
    $tripReaders = @($tripFiles) + @('MainActivity.kt', 'BasalReminder.kt', 'ZoneNotices.kt', 'ZoneText.kt', 'BackupRegistry.kt', 'LocalStores.kt')
    $tripConsumers = @(@($appSources | Where-Object { $_.Name -notin $tripReaders }) +
            @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared") -Recurse -File -Filter *.kt |
                Where-Object { $_.FullName -match '\\src\\commonMain\\' -and $_.Name -ne 'BasalTrip.kt' }) |
        Select-String -CaseSensitive -Pattern 'BasalTrip|TripDose' -List)
    if ($tripConsumers.Count -gt 0) {
        throw "The basal of a trip must never enter a calculation or a suggestion (ADR 0124): $($tripConsumers.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'BasalTripGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the barrier of the trip (ADR 0124)"
    }
    # ADR 0053: the glucose alerts stay on the phone and closed to instrumentation.
    $alertSources = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\alerts") -Recurse -File)
    $alertNetwork = @($alertSources | Select-String -Pattern 'java\.net|HttpURLConnection|okhttp|WebView|Socket' -List)
    if ($alertNetwork.Count -gt 0) {
        throw "The glucose alerts must not send anything (ADR 0053): $($alertNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet -Pattern "GlucoseAlertStorageGuard.activateForInstrumentation()")) {
        throw "The instrumentation runner must activate the glucose alerts barrier (ADR 0053)"
    }
    # ADR 0122: an answer belongs to the event. The app evaluates and answers only through AlertEvents, so no path can
    # sound inside a pause or keep an answer that the rules no longer hold.
    $alertBypass = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main") -Recurse -File -Filter "*.kt" |
        Select-String -Pattern 'CandidateGlucoseAlerts\.(cycle|act)\b' -List)
    if ($alertBypass.Count -gt 0) {
        throw "The app must evaluate and answer the glucose alerts through AlertEvents (ADR 0122): $($alertBypass.Path -join ', ')"
    }
    # ADR 0065: «Estado» and its export stay on the phone, the export is written only through the document picker and
    # the technical log is closed to instrumentation. The shared status module depends on nothing.
    $statusNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\status"),
            (Join-Path $repositoryRoot "shared\local-status\src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net|HttpURLConnection|okhttp|Socket|sendBroadcast|ACTION_SEND|WRITE_EXTERNAL_STORAGE|MANAGE_EXTERNAL_STORAGE|getExternalStorage' -List)
    if ($statusNetwork.Count -gt 0) {
        throw "Estado and its export must not send anything nor write outside the picked document (ADR 0065): $($statusNetwork.Path -join ', ')"
    }
    $statusReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\local-status") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|meallog|dexcomg7|insulin|basal|supplies|injection|mfp|next)|^import (android|java)\.' -List)
    if ($statusReferences.Count -gt 0) {
        throw "The local status module must stay self-contained (ADR 0065): $($statusReferences.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet -Pattern "LocalStatusGuard.activateForInstrumentation()")) {
        throw "The instrumentation runner must activate the local status barrier (ADR 0065)"
    }
    # ADR 0075: the scale module is the device's protocol alone, and its Android side talks to the scale and to nothing
    # else: no network, no storage, no broadcast. A weight is kept in memory only.
    $scaleReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\scale") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|meallog|dexcomg7|insulin|basal|supplies|injection|mfp|next)|^import (android|java)\.' -List)
    if ($scaleReferences.Count -gt 0) {
        throw "The scale module must stay self-contained (ADR 0075): $($scaleReferences.Path -join ', ')"
    }
    $scaleSideEffects = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\scale") -Recurse -File |
        Select-String -Pattern 'java\.net|HttpURLConnection|okhttp|WebView|Socket|sendBroadcast|SQLite|SharedPreferences|java\.io\.File|Log\.' -List)
    if ($scaleSideEffects.Count -gt 0) {
        throw "The scale adapter must not send, store or log anything (ADR 0075): $($scaleSideEffects.Path -join ', ')"
    }
    # ADR 0061: the morning summary uses an inexact local alarm, sends nothing and is closed to instrumentation.
    $morningNetwork = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\morning") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|WebView|Socket|ContentResolver|sendBroadcast|setExact|USE_EXACT_ALARM|SCHEDULE_EXACT_ALARM' -List)
    if ($morningNetwork.Count -gt 0) {
        throw "The morning summary must use an inexact local alarm and send nothing (ADR 0061): $($morningNetwork.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet -Pattern "MorningSummaryGuard.activateForInstrumentation()")) {
        throw "The instrumentation runner must activate the morning summary barrier (ADR 0061)"
    }
    # ADR 0032: the MyFitnessPal import module only interprets the text it is handed. It depends on no other module
    # and on no platform API, opens no connection and holds no session.
    $mfpRoot = Join-Path $repositoryRoot "shared\mfp-import"
    $mfpReferences = @(Get-ChildItem -LiteralPath $mfpRoot -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|profileunavailability|meals|dexcomg7|insulin|next)|^import (android|androidx|java|javax|platform)\.|project\(' -List)
    if ($mfpReferences.Count -gt 0) {
        throw "The MyFitnessPal import module must stay self-contained (ADR 0032): $($mfpReferences.Path -join ', ')"
    }
    $mfpNetwork = @(Get-ChildItem -LiteralPath (Join-Path $mfpRoot "src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|ktor|Socket|WebView|CookieManager|ContentResolver|sendBroadcast' -List)
    if ($mfpNetwork.Count -gt 0) {
        throw "The MyFitnessPal import module must not open connections or hold a session (ADR 0032): $($mfpNetwork.Path -join ', ')"
    }
    # ADR 0032, second delivery: only the link (its session, extraction, hosts, switch, import into drafts, screen,
    # the activity that wires them and their tests) uses the module. The engine, the test calculation, the profile, the
    # dose ledger and Dexcom never see MyFitnessPal data: it reaches a calculation only as a draft the user reviewed.
    $allowedMfpConsumers = @(
        "android\app\build.gradle.kts",
        "android\app\src\main\java\org\bolusai\next\MainActivity.kt",
        "android\app\src\main\java\org\bolusai\next\application\ImportMfpMeal.kt",
        "android\app\src\main\java\org\bolusai\next\application\ReadMfpOnExit.kt",
        "android\app\src\main\java\org\bolusai\next\mfp\MfpExitWatchService.kt",
        "android\app\src\main\java\org\bolusai\next\ui\MfpExitText.kt",
        "android\app\src\main\java\org\bolusai\next\mfp\MfpHosts.kt",
        "android\app\src\main\java\org\bolusai\next\mfp\MfpExtraction.kt",
        "android\app\src\main\java\org\bolusai\next\mfp\MfpWebSession.kt",
        "android\app\src\main\java\org\bolusai\next\ui\MfpLinkModel.kt",
        "android\app\src\main\java\org\bolusai\next\ui\MfpLinkScreen.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\MfpTestData.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\ImportMfpMealTest.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\ReadMfpOnExitTest.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\MfpHostsTest.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\MfpExtractionTest.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\MfpRealStructureTest.kt",
        "android\app\src\test\java\org\bolusai\next\mfp\MfpLinkTextTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\mfp\MfpWebSessionDeviceTest.kt"
    ) | ForEach-Object { Join-Path $repositoryRoot $_ }
    $mfpConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android"), (Join-Path $repositoryRoot "shared"),
            (Join-Path $repositoryRoot "tools") -Recurse -File |
        Where-Object { -not $_.FullName.StartsWith($mfpRoot + "\") -and $_.FullName -notmatch '[\\/]build[\\/]' -and
            $_.Extension -in @(".kt", ".kts", ".java") -and $allowedMfpConsumers -notcontains $_.FullName } |
        Select-String -Pattern 'mfp-import|org\.bolusai\.mfp' -List)
    if ($mfpConsumers.Count -gt 0) {
        throw "Only the MyFitnessPal link files may use the import module (ADR 0032): $($mfpConsumers.Path -join ', ')"
    }
    # The session class is the only production code that can open a connection, and the hosts file is the only one that
    # names an address. No page can call into the app, and nothing points at Legacy, the NAS, Render or the mini PC.
    $appMain = Join-Path $repositoryRoot "android\app\src\main\java"
    $mfpSessionSource = Join-Path $appMain "org\bolusai\next\mfp\MfpWebSession.kt"
    $mfpHostsSource = Join-Path $appMain "org\bolusai\next\mfp\MfpHosts.kt"
    # ADR 0062: the photo transport is the second class that opens connections; ADR 0092: the Nightscout transport the
    # third. ADR 0117: the barcode transport is the fourth and last, with one fixed host.
    $photoTransportSource = Join-Path $appMain "org\bolusai\next\mealphoto\PhotoHttpTransport.kt"
    $productTransportSource = Join-Path $appMain "org\bolusai\next\products\ProductHttpTransport.kt"
    $networkUsers = @(Get-ChildItem -LiteralPath $appMain -Recurse -File |
        Where-Object { $_.FullName -ne $mfpSessionSource -and $_.FullName -ne $photoTransportSource -and $_.FullName -ne $nightscoutTransportSource -and $_.FullName -ne $productTransportSource } |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|ktor|Socket\b|WebView|CookieManager|WebStorage|loadUrl|evaluateJavascript|DownloadManager' -List)
    if ($networkUsers.Count -gt 0) {
        throw "Only the MyFitnessPal session, the photo, Nightscout and barcode transports may open connections (ADR 0032, ADR 0062, ADR 0092, ADR 0117): $($networkUsers.Path -join ', ')"
    }
    $addressUsers = @(Get-ChildItem -LiteralPath $appMain -Recurse -File |
        Where-Object { $_.FullName -ne $mfpHostsSource } |
        Select-String -Pattern 'https?://|wss?://' -List)
    if ($addressUsers.Count -gt 0) {
        throw "Only the MyFitnessPal hosts file may name a network address (ADR 0032): $($addressUsers.Path -join ', ')"
    }
    $mfpHostsText = Get-Content -Raw -LiteralPath $mfpHostsSource
    $namedHosts = @([regex]::Matches($mfpHostsText, '(?i)\b[a-z0-9.-]+\.(com|net|org|io|app|dev|es)\b') | ForEach-Object { $_.Value.ToLowerInvariant() } | Sort-Object -Unique)
    if (($namedHosts -join ",") -cne "challenges.cloudflare.com,myfitnesspal.com,www.myfitnesspal.com") {
        throw "The MyFitnessPal link may only name MyFitnessPal's own hosts and the Cloudflare challenge its sign-in embeds (ADR 0032): $($namedHosts -join ', ')"
    }
    $mfpForbidden = @(Get-ChildItem -LiteralPath $appMain -Recurse -File |
        Select-String -Pattern 'addJavascriptInterface|api/integrations|sync-now|onrender\.com|\b\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b' -List)
    if ($mfpForbidden.Count -gt 0) {
        throw "The app must not expose a JavaScript interface nor name Legacy, NAS, Render or private addresses (ADR 0032): $($mfpForbidden.Path -join ', ')"
    }
    # ADR 0078: no text of the app names bolus_ai, Legacy or Hermes; someone else using it would not know what they are.
    # ADR 0090 adds Techne, the name the rounding by the arrow had there: the app calls it Redondeo segun la flecha.
    # Comments, identifiers and the origin a seed file declares (shown as data in Diagnostico) are not texts of the app.
    $namedInCode = @(Get-ChildItem -LiteralPath $appMain -Recurse -File -Filter *.kt |
        Select-String -CaseSensitive -Pattern '"[^"]*(bolus_ai|Legacy|Hermes|Techne)[^"]*"')
    $appValues = Join-Path $repositoryRoot "android\app\src\main\res\values"
    $namedInValues = @(Get-ChildItem -LiteralPath $appValues -File -Filter *.xml |
        Select-String -CaseSensitive -Pattern '>[^<]*(bolus_ai|Legacy|Hermes|Techne)')
    $named = @($namedInCode) + @($namedInValues)
    if ($named.Count -gt 0) {
        throw "No screen text may name bolus_ai, Legacy, Hermes or Techne (ADR 0078, ADR 0090): $(($named | ForEach-Object { "$($_.Filename):$($_.LineNumber)" }) -join ', ')"
    }
    $mfpSessionText = Get-Content -Raw -LiteralPath $mfpSessionSource
    if ($mfpSessionText -notmatch 'check\(!MfpLinkGuard\.active \|\| answers != null\)' -or
            $mfpSessionText -notmatch 'MfpHosts\.mainFrameAllowed\(url\) else MfpHosts\.resourceAllowed\(url\)' -or
            $mfpSessionText -match 'postUrl|setCookie|getCookie') {
        throw "The MyFitnessPal session must check every request, never post, never read or write a cookie itself and stay closed to instrumentation (ADR 0032)"
    }
    # The link is born off, and instrumentation never reaches the stored switch, the real session or the network.
    if (-not (Select-String -LiteralPath (Join-Path $appMain "org\bolusai\next\mfp\MfpLinkSwitch.kt") -SimpleMatch -Quiet `
            -Pattern 'preferences.getBoolean(KEY, false)')) {
        throw "The MyFitnessPal link must be off by default (ADR 0032)"
    }
    # ADR 0035: reading on leaving MyFitnessPal is born off too, never outlives the link, and the service checks the
    # switch on every event and before every reading.
    $exitSwitchText = Get-Content -Raw -LiteralPath (Join-Path $appMain "org\bolusai\next\mfp\MfpLinkSwitch.kt")
    $exitServiceText = Get-Content -Raw -LiteralPath (Join-Path $appMain "org\bolusai\next\mfp\MfpExitWatchService.kt")
    if (-not $exitSwitchText.Contains('enabled && preferences.getBoolean(READ_ON_EXIT_KEY, false)') -or
            -not $exitSwitchText.Contains('if (!enabled) putBoolean(READ_ON_EXIT_KEY, false)') -or
            ([regex]::Matches($exitServiceText, 'MainActivity\.mfpSwitch\(applicationContext\)')).Count -ne 2 -or
            ([regex]::Matches($exitServiceText, '\.readOnExit')).Count -ne 2) {
        throw "Reading on leaving MyFitnessPal must be off by default, end with the link and be checked by the service on every event and reading (ADR 0035)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'MfpLinkGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the MyFitnessPal barrier (ADR 0032)"
    }
    # ADR 0062: the photo estimate module only builds requests and reads answers. It depends on no other module and on
    # no platform API and opens no connection; the transport refuses under instrumentation, sends HTTPS only to the
    # provider hosts and plain HTTP only to checked local addresses; the estimate writes drafts and nothing else.
    $photoRoot = Join-Path $repositoryRoot "shared\meal-photo-estimate"
    $photoReferences = @(Get-ChildItem -LiteralPath $photoRoot -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|profileunavailability|meals|dexcomg7|insulin|mfp|next)|^import (android|androidx|java|javax|platform)\.|project\(' -List)
    if ($photoReferences.Count -gt 0) {
        throw "The photo estimate module must stay self-contained (ADR 0062): $($photoReferences.Path -join ', ')"
    }
    $photoNetwork = @(Get-ChildItem -LiteralPath (Join-Path $photoRoot "src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|ktor|Socket\b|WebView|CookieManager|ContentResolver' -List)
    if ($photoNetwork.Count -gt 0) {
        throw "The photo estimate module must not open connections (ADR 0062): $($photoNetwork.Path -join ', ')"
    }
    # ADR 0094: CameraX is used by the camera class of Escanear only, which takes the photo into memory: no output
    # file, no MediaStore entry and no file stream.
    $plateCameraSource = Join-Path $appMain "org\bolusai\next\mealphoto\PlateCamera.kt"
    $cameraUsers = @(Get-ChildItem -LiteralPath $appMain -Recurse -File -Filter *.kt |
        Where-Object { $_.FullName -ne $plateCameraSource } |
        Select-String -Pattern 'androidx\.camera\.' -List)
    if ($cameraUsers.Count -gt 0) {
        throw "Only the camera of Escanear may use CameraX (ADR 0094): $($cameraUsers.Path -join ', ')"
    }
    $plateCameraText = Get-Content -Raw -LiteralPath $plateCameraSource
    if (-not $plateCameraText.Contains('ImageCapture.OnImageCapturedCallback()') -or
            $plateCameraText -match 'OutputFileOptions|MediaStore|FileOutputStream|java\.io\.File\b|Log\.|println|printStackTrace') {
        throw "The camera of Escanear must take the photo into memory and write and log nothing (ADR 0094)"
    }
    $photoTransportText = Get-Content -Raw -LiteralPath $photoTransportSource
    if (-not $photoTransportText.Contains('if (MealPhotoGuard.active) return PhotoExchange.Refused(EstimateFailure.UNREACHABLE)') -or
            -not $photoTransportText.Contains('if (url.host !in ProviderEndpoints.httpsHosts || url.port != HTTPS_PORT)') -or
            -not $photoTransportText.Contains('addresses.any { !LocalNetwork.isLocal(it.address) }') -or
            -not $photoTransportText.Contains('connection.instanceFollowRedirects = false') -or
            $photoTransportText -match 'Log\.|println|printStackTrace') {
        throw "The photo transport must refuse under instrumentation, reach only the provider hosts or checked local addresses, never follow redirects and never log (ADR 0062)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'MealPhotoGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the photo estimate barrier (ADR 0062)"
    }
    # ADR 0117: the barcode. The module reads answers and opens nothing; the transport sends one GET to the fixed host,
    # refuses under instrumentation, follows no redirect and logs nothing; the products used stay in an append-only store.
    $productReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\product-lookup") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|meals|meallog|plate|dexcomg7|insulin|mfp|next)|^import (android|androidx|java|javax|platform)\.|project\(|java\.net\.|okhttp|ktor|Socket\b' -List)
    if ($productReferences.Count -gt 0) {
        throw "The product lookup module must stay self-contained and open no connection (ADR 0117): $($productReferences.Path -join ', ')"
    }
    $productTransportText = Get-Content -Raw -LiteralPath $productTransportSource
    if (-not $productTransportText.Contains('if (ProductGuard.active) return ProductExchange.Failed(ProductCauses.CONNECTION_FAILED)') -or
            -not $productTransportText.Contains('open(URL("https", ProductEndpoint.HOST, ProductEndpoint.path(code)))') -or
            -not $productTransportText.Contains('connection.instanceFollowRedirects = false') -or
            -not $productTransportText.Contains('connection.requestMethod = "GET"') -or
            [regex]::Matches($productTransportText, 'setRequestProperty\(').Count -ne 2 -or
            [regex]::Matches($productTransportText, '\bURL\(').Count -ne 1 -or
            $productTransportText -cmatch 'doOutput|\.outputStream|Log\.|println|printStackTrace') {
        throw "The barcode transport must refuse under instrumentation and send one GET to the fixed host, without redirects, personal data or logs (ADR 0117)"
    }
    $productStoreText = Get-Content -Raw -LiteralPath (Join-Path $appMain "org\bolusai\next\products\SqliteProductStore.kt")
    if ($productStoreText -notmatch 'product_uses_immutable_update' -or $productStoreText -notmatch 'product_uses_immutable_delete') {
        throw "The products used must stay append-only (ADR 0117)"
    }
    $zxingUsers = @(Get-ChildItem -LiteralPath $appMain -Recurse -File -Filter *.kt |
        Where-Object { $_.Name -ne 'BarcodeDecoder.kt' } | Select-String -Pattern 'com\.google\.(zxing|mlkit)' -List)
    if ($zxingUsers.Count -gt 0 -or -not (Test-Path -LiteralPath (Join-Path $repositoryRoot "docs\licenses\Apache-2.0-ZXing.txt"))) {
        throw "Only the barcode decoder uses ZXing, with its licence in docs/licenses (ADR 0117): $($zxingUsers.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'ProductGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the barcode barrier (ADR 0117)"
    }
    # ADR 0092: the external writes. The planner module is pure and self-contained; only the Nightscout transport opens
    # a connection and only the Dexcom emitter sends a broadcast, to the Dexcom app alone; every switch is born off;
    # instrumentation reaches neither the stored settings nor the network nor the Dexcom app; no log, register or
    # other shared module knows the outbox.
    $externalSyncRoot = Join-Path $repositoryRoot "shared\external-sync"
    $externalSyncReferences = @(Get-ChildItem -LiteralPath $externalSyncRoot -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'org\.bolusai\.(engine|profile|profileunavailability|meals|dexcomg7|basal|mfp|mealphoto|next)|^import (android|androidx|java|javax|platform)\.' -List)
    if ($externalSyncReferences.Count -gt 0) {
        throw "The external-sync module must stay self-contained (ADR 0092): $($externalSyncReferences.Path -join ', ')"
    }
    $externalSyncNetwork = @(Get-ChildItem -LiteralPath (Join-Path $externalSyncRoot "src\commonMain") -Recurse -File |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|ktor|Socket\b|WebView|ContentResolver|sendBroadcast' -List)
    if ($externalSyncNetwork.Count -gt 0) {
        throw "The external-sync module must not open connections nor send broadcasts (ADR 0092): $($externalSyncNetwork.Path -join ', ')"
    }
    $externalSyncKnownBy = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' -and -not $_.FullName.StartsWith($externalSyncRoot + "\") } |
        Select-String -Pattern 'org\.bolusai\.externalsync|external-sync' -List)
    if ($externalSyncKnownBy.Count -gt 0) {
        throw "No other shared module may know the external writes (ADR 0092): $($externalSyncKnownBy.Path -join ', ')"
    }
    $dexcomEmitterSource = Join-Path $appMain "org\bolusai\next\externalsync\DexcomEventEmitter.kt"
    $broadcastSenders = @(Get-ChildItem -LiteralPath $appMain -Recurse -File |
        Where-Object { $_.FullName -ne $dexcomEmitterSource } |
        Select-String -Pattern 'EventInjectorReceiver|ADD_INSULIN_EVENT|ADD_MEAL_EVENT|DexcomContract\.(PACKAGE|RECEIVER|ACTION_)' -List)
    if ($broadcastSenders.Count -gt 0) {
        throw "Only the Dexcom emitter may address the Dexcom app (ADR 0092): $($broadcastSenders.Path -join ', ')"
    }
    $externalSyncSendBroadcast = @(Get-ChildItem -LiteralPath (Join-Path $appMain "org\bolusai\next\externalsync") -File |
        Where-Object { $_.FullName -ne $dexcomEmitterSource } | Select-String -Pattern 'sendBroadcast' -List)
    $emitterText = Get-Content -Raw -LiteralPath $dexcomEmitterSource
    if ($externalSyncSendBroadcast.Count -gt 0 -or
            ([regex]::Matches($emitterText, 'sendBroadcast\(')).Count -ne 1 -or
            -not $emitterText.Contains('if (ExternalSyncGuard.active)') -or
            -not $emitterText.Contains('setClassName(DexcomContract.PACKAGE, DexcomContract.RECEIVER)') -or
            $emitterText -match 'sendOrderedBroadcast|sendStickyBroadcast|Log\.|println') {
        throw "The Dexcom emitter must be the only sender, send one explicit broadcast to the Dexcom receiver, refuse under instrumentation and never log (ADR 0092)"
    }
    $nightscoutTransportText = Get-Content -Raw -LiteralPath $nightscoutTransportSource
    if (-not $nightscoutTransportText.Contains('if (ExternalSyncGuard.active) return NsExchange.Refused(ExternalSyncCodes.UNAVAILABLE_IN_INSTRUMENTATION)') -or
            -not $nightscoutTransportText.Contains('connection.instanceFollowRedirects = false') -or
            -not $nightscoutTransportText.Contains('addresses.any { !LocalNetwork.isLocal(it.address) }') -or
            -not $nightscoutTransportText.Contains('KeyStore.getInstance("AndroidCAStore")') -or
            -not $nightscoutTransportText.Contains('.filter { it.startsWith(SYSTEM_ALIAS) }') -or
            -not $nightscoutTransportText.Contains('TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(system) }') -or
            ([regex]::Matches($nightscoutTransportText, 'SSLContext\.getInstance')).Count -ne 1 -or
            $nightscoutTransportText -match 'X509TrustManager|HostnameVerifier|hostnameVerifier|checkServerTrusted|onReceivedSslError|SslErrorHandler|ALLOW_ALL|setDefault|Log\.|println|printStackTrace') {
        throw "The Nightscout transport must refuse under instrumentation, trust only the system authorities, keep the hostname verification, never follow redirects, reach plain HTTP only on checked local addresses and never log (ADR 0092)"
    }
    $externalSettingsText = Get-Content -Raw -LiteralPath (Join-Path $appMain "org\bolusai\next\externalsync\ExternalSyncSettingsStore.kt")
    # Review S1: a switch is on only with its flag and its instant; while a restore is marked, every switch reads off.
    if (-not $externalSettingsText.Contains('override fun flag(key: String) = preferences.getBoolean(key, false)') -or
            -not $externalSettingsText.Contains('return if (values.flag(ON + name) && since != null) WriteSwitch(true, since) else WriteSwitch.OFF') -or
            -not $externalSettingsText.Contains('ExternalSettingsRules.whileRestoring(') -or
            $externalSettingsText -match 'Log\.|println') {
        throw "Every external write must be off by default and while a restore is marked, and the settings must never be logged (ADR 0092)"
    }
    $externalSyncKnownByLogs = @(Get-ChildItem -LiteralPath (Join-Path $appMain "org\bolusai\next\doses"), (Join-Path $appMain "org\bolusai\next\meallog"),
            (Join-Path $appMain "org\bolusai\next\basal") -Recurse -File |
        Select-String -Pattern 'externalsync|sendBroadcast|java\.net\.' -List)
    if ($externalSyncKnownByLogs.Count -gt 0) {
        throw "The dose, meal and basal stores must not know the external writes (ADR 0092): $($externalSyncKnownByLogs.Path -join ', ')"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'ExternalSyncGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the external writes barrier (ADR 0092)"
    }
    if (Select-String -LiteralPath (Join-Path $appMain "org\bolusai\next\application\ImportPhotoEstimate.kt") -Pattern 'org\.bolusai\.(engine|insulin|profile)|\.select\(|TestCalculation' -Quiet) {
        throw "The photo estimate must only write meal drafts (ADR 0062)"
    }
    # A MyFitnessPal meal reaches a calculation only as a reviewed draft: the import writes drafts and nothing else.
    if (Select-String -LiteralPath (Join-Path $appMain "org\bolusai\next\application\ImportMfpMeal.kt") -Pattern 'org\.bolusai\.(engine|insulin|profile)|\.select\(|TestCalculation' -Quiet) {
        throw "The MyFitnessPal import must only write meal drafts (ADR 0032)"
    }
    # ADR 0035: the reading on leaving MyFitnessPal and its notice do the same and nothing more.
    $exitWriters = @("application\ReadMfpOnExit.kt", "mfp\MfpExitWatchService.kt", "mfp\MfpReviewNotifier.kt", "mfp\MfpExitTracker.kt") |
        ForEach-Object { Join-Path $appMain "org\bolusai\next\$_" }
    if (@(Select-String -LiteralPath $exitWriters -Pattern 'org\.bolusai\.(engine|insulin|profile)|\.select\(|TestCalculation|sendBroadcast|rootInActiveWindow|\.windows\b|performAction|performGlobalAction' -List).Count -gt 0) {
        throw "The reading on leaving MyFitnessPal must only write meal drafts and never read or act on a screen (ADR 0035)"
    }
    # ADR 0064: the coverage line of its notice only reads the drafts and the dose ledger.
    if (Select-String -LiteralPath (Join-Path $appMain "org\bolusai\next\application\MealCoverageNotice.kt") -Pattern '\.append\(|noteDose|\.save\(|\.select\(|CandidateEngine|TestCalculation' -Quiet) {
        throw "The coverage line of the MyFitnessPal notice must only read drafts and the dose ledger (ADR 0064)"
    }
    # ADR 0030: the shadow replay is offline and read-only. Its engine package, tool and extractor never open a
    # connection, send a broadcast or touch a database, and no export of real Legacy rows is ever committed.
    $shadowSources = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine\src\commonMain\kotlin\org\bolusai\engine\shadow"),
            (Join-Path $repositoryRoot "tools\shadow-replay\src\main"), (Join-Path $repositoryRoot "scripts\shadow") -Recurse -File |
        Where-Object { $_.Extension -in @(".kt", ".py") } |
        Select-String -Pattern 'java\.net\.|HttpURLConnection|okhttp|Socket|sendBroadcast|java\.sql|^\s*(import|from)\s+(socket|urllib|http|requests|psycopg|sqlalchemy|asyncpg|subprocess)\b' -List)
    if ($shadowSources.Count -gt 0) {
        throw "The shadow replay must stay offline and read-only (ADR 0030): $($shadowSources.Path -join ', ')"
    }
    $shadowExports = @(git -C $repositoryRoot ls-files -- "*.jsonl" "*shadow*.txt" |
        Where-Object { $_ -notmatch '^scripts/shadow/fixtures/synthetic-' })
    if ($shadowExports.Count -gt 0) {
        throw "Only synthetic shadow fixtures may be committed (ADR 0030): $($shadowExports -join ', ')"
    }
    $shadowFixtures = Join-Path $repositoryRoot "scripts\shadow\fixtures"
    $shadowActual = & python -I (Join-Path $repositoryRoot "scripts\shadow\extract_legacy_calculations.py") `
        --rows (Join-Path $shadowFixtures "synthetic-rows.jsonl") --settings (Join-Path $shadowFixtures "synthetic-settings.json") `
        --legacy-sha e48c4ab896751091f323379b17c6211aff793487 --config-hash synthetic-hash-1 --quiet
    if ($LASTEXITCODE -ne 0) {
        throw "The shadow extractor failed on its synthetic fixture (ADR 0030)"
    }
    $shadowExpected = (Get-Content -Raw -Encoding UTF8 -LiteralPath (Join-Path $shadowFixtures "synthetic-expected.txt")) -replace "`r`n", "`n"
    if ((($shadowActual -join "`n") + "`n") -cne $shadowExpected) {
        throw "The shadow extractor output differs from scripts/shadow/fixtures/synthetic-expected.txt (ADR 0030)"
    }
    # The fit of the personal forecast models works from aggregates only; its self-test recovers a known relation.
    $fitSelfTest = & python -I (Join-Path $repositoryRoot "scripts\shadow\forecast_personal_fit.py") --self-test
    if ($LASTEXITCODE -ne 0 -or ($fitSelfTest -join "`n") -cne "self-test ok") {
        throw "scripts/shadow/forecast_personal_fit.py failed its self-test"
    }
    foreach ($private in @("notes", "synthetic free text", "synthetic-user", "2000-01-01", "created_at", "entered_by")) {
        if ($shadowExpected.Contains($private)) {
            throw "The minimised shadow export must not carry '$private' (ADR 0030)"
        }
    }
    # ADR 0024: test results stay in memory. The test calculation never persists, confirms or synchronises anything.
    foreach ($testCalculation in @("android\app\src\main\java\org\bolusai\next\application\TestCalculation.kt",
            "android\app\src\main\java\org\bolusai\next\ui\TestCalculationScreen.kt",
            # ADR 0125: neither does the emergency calculator.
            "android\app\src\main\java\org\bolusai\next\application\EmergencyCalculation.kt",
            "android\app\src\main\java\org\bolusai\next\ui\EmergencyScreen.kt")) {
        if (Select-String -LiteralPath (Join-Path $repositoryRoot $testCalculation) -Pattern 'Sqlite|Repository|appendConfirmation|\.record\(|\.save\(|\.select\(' -Quiet) {
            throw "The test calculation must not persist, confirm or record anything (ADR 0024): $testCalculation"
        }
    }

    # ADR 0021: ScreenRenderer only receives composed lines; it never reads the log nor knows its domain types.
    if (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\ui\ScreenRenderer.kt") -Pattern 'org\.bolusai\.dexcomg7|DexcomLogModel|readDexcomObservationLog' -Quiet) {
        throw "ScreenRenderer must only receive the composed Dexcom log lines (ADR 0021)"
    }

    # ADR 0012 and ADR 0024: the engine never depends on the profile module; the Android test calculation translates
    # the profile into explicit engine inputs. The Bolo overview keeps reporting the profile as unavailable.
    $engineReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\bolus-engine") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'clinical-profile|profile-unavailability|org\.bolusai\.profile' -List)
    if ($engineReferences.Count -gt 0) {
        throw "The bolus engine must not depend on the clinical profile: $($engineReferences.Path -join ', ')"
    }
    # ADR 0015, D8: the translator ProfileGateState -> contract v2 depends on the profile and the contract, never the
    # other way round, and no consumer is connected to it yet.
    $profileReferences = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "shared\clinical-profile") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' } |
        Select-String -Pattern 'bolus-engine|org\.bolusai\.engine|profile-unavailability|org\.bolusai\.profileunavailability' -List)
    if ($profileReferences.Count -gt 0) {
        throw "The clinical profile must not depend on the contract or its translator: $($profileReferences.Path -join ', ')"
    }
    # ADR 0016, option A, and ADR 0017: only the profile screen and the blocking details of Bolo and Diagnostico (their
    # model, their pure blocks, the screen and their tests) may use the translator. ReadOverview, ScreenRenderer, the
    # engine and any other Android source stay without it.
    $allowedTranslatorConsumers = @(
        "android\app\build.gradle.kts",
        "android\app\src\main\java\org\bolusai\next\ui\ProfileUnavailabilityBlock.kt",
        "android\app\src\main\java\org\bolusai\next\ui\BlockingDetails.kt",
        "android\app\src\main\java\org\bolusai\next\ui\ClinicalProfileModel.kt",
        "android\app\src\main\java\org\bolusai\next\ui\ClinicalProfileScreen.kt",
        "android\app\src\test\java\org\bolusai\next\ProfileUnavailabilityBlockTest.kt",
        "android\app\src\test\java\org\bolusai\next\BlockingDetailsTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\ClinicalProfileUnavailabilityDeviceTest.kt",
        "android\app\src\androidTest\java\org\bolusai\next\BolusProfileDetailsDeviceTest.kt"
    ) | ForEach-Object { Join-Path $repositoryRoot $_ }
    $translatorConsumers = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android"), (Join-Path $repositoryRoot "shared\meal-drafts") -Recurse -File |
        Where-Object { $_.FullName -notmatch '\\build\\' -and $_.Extension -in @(".kt", ".kts", ".java", ".xml") } |
        Where-Object { $allowedTranslatorConsumers -notcontains $_.FullName } |
        Select-String -Pattern 'profile-unavailability|org\.bolusai\.profileunavailability|ProfileUnavailability' -List)
    if ($translatorConsumers.Count -gt 0) {
        throw "Only the profile screen and the blocking details may use the profile unavailability translator (ADR 0016, ADR 0017): $($translatorConsumers.Path -join ', ')"
    }
    # ADR 0017, section 14: only Ajustes -> Calculo, the destinations that show the profile report and, since ADR 0036,
    # Inicio start profile reads, through ensureLoaded(). Nothing outside the profile screen retries, and the list is closed.
    $mainSources = Join-Path $repositoryRoot "android\app\src\main"
    $allowedEnsureLoaded = @("ClinicalProfileModel.kt", "ClinicalProfileScreen.kt", "MainActivity.kt")
    $ensureLoadedCallers = @(Get-ChildItem -LiteralPath $mainSources -Recurse -File -Include *.kt, *.java |
        Where-Object { $allowedEnsureLoaded -notcontains $_.Name } |
        Select-String -Pattern 'ensureLoaded' -List)
    if ($ensureLoadedCallers.Count -gt 0) {
        throw "Only the profile screen and the blocking details may start profile reads (ADR 0017): $($ensureLoadedCallers.Path -join ', ')"
    }
    $mainActivityEnsureLoaded = @(Select-String -LiteralPath (Join-Path $mainSources "java\org\bolusai\next\MainActivity.kt") -Pattern 'ensureLoaded\(')
    # ADR 0036: the summary of Inicio is the second and last caller; its IOB needs the insulin action of the profile.
    if ($mainActivityEnsureLoaded.Count -ne 2) {
        throw "MainActivity must start profile reads only for the blocking details (ADR 0017) and the summary of Inicio (ADR 0036)"
    }
    # The profile model is reachable only from its own screen and the activity, and the activity never retries.
    $profileModelUsers = @(Get-ChildItem -LiteralPath $mainSources -Recurse -File -Include *.kt, *.java |
        Where-Object { $allowedEnsureLoaded -notcontains $_.Name } |
        Select-String -Pattern 'ClinicalProfileModel' -List)
    if ($profileModelUsers.Count -gt 0) {
        throw "Only the profile screen and MainActivity may use the profile model (ADR 0017): $($profileModelUsers.Path -join ', ')"
    }
    if (Select-String -LiteralPath (Join-Path $mainSources "java\org\bolusai\next\MainActivity.kt") -Pattern 'profile\.retry\(' -Quiet) {
        throw "Bolo and Diagnostico never retry profile reads (ADR 0017, B6)"
    }
    # Every instrumentation class that launches the activity injects a synthetic profile repository: Bolo and
    # Diagnostico read the profile, and tests never open the app's own clinical-profile.db.
    $unisolatedLaunches = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest") -Recurse -File -Include *.kt |
        Where-Object { (Select-String -LiteralPath $_.FullName -Pattern 'ActivityScenario\.launch\(MainActivity' -Quiet) -and
            -not (Select-String -LiteralPath $_.FullName -Pattern 'profileRepositoryFactory\s*=\s*\{' -Quiet) })
    if ($unisolatedLaunches.Count -gt 0) {
        throw "Instrumentation launching MainActivity must inject a synthetic profile repository (ADR 0017): $($unisolatedLaunches.FullName -join ', ')"
    }
    # The runtime barrier is the real protection: the app tests run with the runner that activates it in
    # Instrumentation.onCreate, before Application.onCreate and any activity. The authoritative check of what runs
    # earlier reads the packaged APK manifests (above). This early check of the main source manifest only gives a
    # clearer message at the source. These static checks only keep it wired.
    [xml]$appManifest = Get-Content -LiteralPath (Join-Path $repositoryRoot "android\app\src\main\AndroidManifest.xml") -Raw
    $androidNamespace = "http://schemas.android.com/apk/res/android"
    $appApplication = $appManifest.SelectSingleNode("/manifest/application")
    if ($null -eq $appApplication -or $appApplication.HasAttribute("name", $androidNamespace) -or
            $appManifest.SelectNodes("//provider").Count -gt 0) {
        throw "The app must declare no Application class or content provider: they run before the instrumentation barrier (ADR 0017)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\build.gradle.kts") -SimpleMatch -Quiet `
            -Pattern 'testInstrumentationRunner = "org.bolusai.next.ProfileIsolationTestRunner"')) {
        throw "App instrumentation must run with ProfileIsolationTestRunner (ADR 0017)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $mainSources "java\org\bolusai\next\profile\SqliteClinicalProfileRepository.kt") -SimpleMatch -Quiet `
            -Pattern 'init { ProfileStorageGuard.checkDatabase(context.applicationContext, name) }')) {
        throw "The profile repository must check the instrumentation barrier before opening its file (ADR 0017)"
    }
    # ADR 0021, follow-up to the 2026-10-11 review: the same barrier protects the app's own dexcom-observations.db. The
    # runner activates it, the store and the Diagnostico reader check it before touching the file, the reader only
    # summarises an existing log after checking it read-only, and every test that visits Diagnostico injects a synthetic
    # reader.
    $dexcomStorageSources = Join-Path $mainSources "java\org\bolusai\next\glucose\dexcom\storage"
    if (-not (Select-String -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest\java\org\bolusai\next\ProfileIsolationTestRunner.kt") -SimpleMatch -Quiet `
            -Pattern 'DexcomStorageGuard.activateForInstrumentation()')) {
        throw "The instrumentation runner must activate the Dexcom storage barrier (ADR 0021)"
    }
    if (-not (Select-String -LiteralPath (Join-Path $dexcomStorageSources "SqliteDexcomObservationStore.kt") -SimpleMatch -Quiet `
            -Pattern 'init { DexcomStorageGuard.checkDatabase(context.applicationContext, name) }')) {
        throw "The Dexcom observation store must check the instrumentation barrier before opening its file (ADR 0021)"
    }
    $dexcomLogReaderSource = Join-Path $dexcomStorageSources "DexcomLogReader.kt"
    if (-not (Select-String -LiteralPath $dexcomLogReaderSource -SimpleMatch -Quiet -Pattern 'DexcomStorageGuard.checkDatabase(context.applicationContext, name)') -or
            -not (Select-String -LiteralPath $dexcomLogReaderSource -SimpleMatch -Quiet -Pattern '.use { it.summaryOfExisting() }') -or
            (Select-String -LiteralPath $dexcomLogReaderSource -Pattern '\.summary\(\)|\.read\(\)|\.record\(' -Quiet)) {
        throw "Diagnostico must read the Dexcom log only through the guarded read-only summary of an existing file (ADR 0021, F4)"
    }
    $unisolatedDiagnostics = @(Get-ChildItem -LiteralPath (Join-Path $repositoryRoot "android\app\src\androidTest") -Recurse -File -Include *.kt |
        Where-Object { (Select-String -LiteralPath $_.FullName -Pattern 'ActivityScenario\.launch\(MainActivity' -Quiet) -and
            (Select-String -LiteralPath $_.FullName -Pattern 'native/diagnostics|Destination\.DIAGNOSTICS|Destination\.entries' -Quiet) -and
            -not (Select-String -LiteralPath $_.FullName -Pattern 'dexcomLogReader\s*=\s*\{' -Quiet) })
    if ($unisolatedDiagnostics.Count -gt 0) {
        throw "Instrumentation visiting Diagnostico must inject a synthetic Dexcom log reader (ADR 0021): $($unisolatedDiagnostics.FullName -join ', ')"
    }
    $blockingDetailsSource = Join-Path $mainSources "java\org\bolusai\next\ui\BlockingDetails.kt"
    # ADR 0077 removed «Sin conexión», a copy of the emergency calculator; the list only got shorter.
    $expectedDestinations = 'setOf(Destination.BOLUS, Destination.MANUAL, Destination.DIAGNOSTICS)'
    if (-not (Select-String -LiteralPath $blockingDetailsSource -SimpleMatch -Pattern $expectedDestinations -Quiet)) {
        throw "The blocking details destinations must stay Bolo and Diagnostico only (ADR 0017, B10)"
    }
    $mainActivitySource = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\MainActivity.kt"
    if (Select-String -LiteralPath $mainActivitySource -Pattern 'InputUnavailability|UnavailabilityReasonV2' -Quiet) {
        throw "MainActivity must not build contract v2 reports (ADR 0016)"
    }
    $overviewSource = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\application\ReadOverview.kt"
    if (Select-String -LiteralPath $overviewSource -Pattern 'org\.bolusai\.profile|ClinicalProfile|ProfileGate|InputUnavailability|UnavailabilityReasonV2' -Quiet) {
        throw "The Bolo overview must keep reporting the profile as unavailable (ADR 0012)"
    }
    # ADR 0014 and ADR 0017: the renderer receives composed lines only and never reads the profile, its confirmations
    # or contract v2 types.
    $rendererSource = Join-Path $repositoryRoot "android\app\src\main\java\org\bolusai\next\ui\ScreenRenderer.kt"
    if (Select-String -LiteralPath $rendererSource -Pattern 'org\.bolusai\.profile|ClinicalProfile|ProfileGate|Confirmation|InputUnavailability|UnavailabilityReasonV2' -Quiet) {
        throw "ScreenRenderer must not read the clinical profile, its confirmations or contract v2 types (ADR 0014, ADR 0017)"
    }

    $workflowDirectory = Join-Path $repositoryRoot ".github\workflows"
    $canonicalWorkflow = Join-Path $workflowDirectory "verify.yml"
    if (-not (Test-Path -LiteralPath $canonicalWorkflow -PathType Leaf)) {
        throw "The canonical Windows verification workflow is missing"
    }
    $canonicalWorkflowContent = Get-Content -Raw -LiteralPath $canonicalWorkflow
    if ([string]::IsNullOrWhiteSpace($canonicalWorkflowContent)) {
        throw "The canonical Windows verification workflow is empty"
    }

    $expectedCanonicalWorkflow = @'
name: Verify

on:
  pull_request:
  push:
    branches:
      - main

permissions:
  contents: read

jobs:
  windows:
    name: Windows verification
    runs-on: windows-latest
    steps:
      - uses: actions/checkout@v5
      - uses: actions/setup-java@v5
        with:
          distribution: temurin
          java-version: "21"
      - uses: gradle/actions/setup-gradle@v6
      - uses: actions/setup-python@v6
        with:
          python-version: "3.13"
      - name: Verify
        shell: pwsh
        run: .\scripts\verify.ps1
'@
    $normalizedWorkflow = ($canonicalWorkflowContent -replace "`r`n", "`n").Trim()
    $normalizedExpectedWorkflow = ($expectedCanonicalWorkflow -replace "`r`n", "`n").Trim()
    if ($normalizedWorkflow -cne $normalizedExpectedWorkflow) {
        throw "The canonical Windows verification workflow differs from the approved executable template"
    }

    $workflowFiles = @(
        Get-ChildItem -LiteralPath $workflowDirectory -File |
            Where-Object { $_.Extension -in @(".yml", ".yaml") }
    )
    if ($workflowFiles.Count -eq 0) {
        throw "No GitHub workflow files were found"
    }
    $forbiddenAutomaticIosPatterns = @(
        "(?i)macos",
        "(?i)iosSimulatorArm64Test",
        "(?i)linkDebugFrameworkIosSimulatorArm64",
        "(?i)verify-swift\.sh"
    )
    foreach ($workflowFile in $workflowFiles) {
        foreach ($pattern in $forbiddenAutomaticIosPatterns) {
            if (Select-String -LiteralPath $workflowFile.FullName -Pattern $pattern -Quiet) {
                throw "Automatic GitHub macOS/iOS verification is disabled by ADR 0004: $($workflowFile.Name) matches $pattern"
            }
        }
    }

    git diff --check
    if ($LASTEXITCODE -ne 0) {
        throw "git diff --check found whitespace errors"
    }

    # ADR 0024 and ADR 0026: the committed Legacy vectors must be reproducible from the pinned public Legacy SHA. The
    # verifier fetches one commit into a temporary directory, never pushes and runs only the read-only capture scripts.
    # Offline work may skip it explicitly; CI never does.
    if ($SkipLegacyVectors) {
        Write-Warning "Legacy vector reproduction skipped (-SkipLegacyVectors): the committed vectors were not re-captured"
    }
    else {
        $python = @(Get-Command python, python3 -CommandType Application -ErrorAction SilentlyContinue)
        if ($python.Count -eq 0) {
            throw "Python is required to reproduce the Legacy vectors; use -SkipLegacyVectors only when offline"
        }
        & $python[0].Source -I (Join-Path $PSScriptRoot "legacy-vectors\verify_legacy_vectors.py")
        if ($LASTEXITCODE -ne 0) {
            throw "The committed Legacy vectors do not reproduce from the pinned Legacy SHA (ADR 0024, ADR 0026)"
        }
    }

    if ($DeviceTests) {
        # Explicit opt-in: installs Next plus disposable synthetic test APKs only.
        $deviceRows = @(adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S+\s+(device|offline|unauthorized)$' })
        if ($deviceRows.Count -ne 1 -or $deviceRows[0] -notmatch '\sdevice$') {
            throw "Device tests require exactly one authorized USB device"
        }
        $deviceApi = (adb shell getprop ro.build.version.sdk).Trim()
        if ($LASTEXITCODE -ne 0 -or $deviceApi -notmatch '^\d+$' -or [int]$deviceApi -lt 34) {
            throw "Cross-UID identity sharing tests require Android API 34 or newer"
        }
        $fixturePackage = "org.bolusai.next.senderfixture"
        $testPackage = "org.bolusai.next.test"
        foreach ($package in @($fixturePackage, $testPackage)) {
            $existingPackage = @(adb shell pm path $package)
            if ($existingPackage -match '^package:') {
                throw "Disposable test package already exists; refusing to overwrite or remove it: $package"
            }
        }
        # The files about to be installed must be the ones whose manifests passed the isolation check (ADR 0017).
        if ((Get-FileHash -LiteralPath $debugApk -Algorithm SHA256).Hash -ne $instrumentationIsolation.AppSha256 -or
            (Get-FileHash -LiteralPath $androidTestApk -Algorithm SHA256).Hash -ne $instrumentationIsolation.TestSha256) {
            throw "The APKs changed after the instrumentation isolation check; refusing to install them (ADR 0017)"
        }
        $installedTestPackages = [System.Collections.Generic.List[string]]::new()
        try {
            adb install -r $debugApk
            if ($LASTEXITCODE -ne 0) { throw "Next APK installation failed" }
            $testApks = @(
                @{ Package = $fixturePackage; Path = Join-Path $repositoryRoot "android\sender-fixture\build\outputs\apk\debug\sender-fixture-debug.apk" },
                @{ Package = $testPackage; Path = $androidTestApk }
            )
            foreach ($testApk in $testApks) {
                adb install -t $testApk.Path
                if ($LASTEXITCODE -ne 0) { throw "Synthetic test APK installation failed" }
                $installedTestPackages.Add($testApk.Package)
            }
            # Wake the display without dismissing the keyguard or changing device settings. The test activity uses
            # its own show-when-locked/keep-screen-on window; a dozing Pixel otherwise skips the screenshot frames.
            adb shell input keyevent KEYCODE_WAKEUP
            if ($LASTEXITCODE -ne 0) { throw "Could not wake the display for UI instrumentation" }
            # Direct instrumentation avoids collecting unrelated device logcat or clinical data.
            $instrumentation = @(adb shell am instrument -w -r `
                -e class org.bolusai.next.glucose.dexcom.AndroidDexcomSenderEvidenceTest,org.bolusai.next.NavigationDeviceTest,org.bolusai.next.MealDraftDeviceTest,org.bolusai.next.MealFormDeviceTest,org.bolusai.next.meals.SqliteMealRepositoryDeviceTest,org.bolusai.next.DarkThemeDeviceTest,org.bolusai.next.TestCalculationDeviceTest,org.bolusai.next.GlucoseChartDeviceTest,org.bolusai.next.profile.SqliteClinicalProfileRepositoryDeviceTest,org.bolusai.next.profile.ClinicalProfileConfirmationDeviceTest,org.bolusai.next.profile.ClinicalProfileLimitsDeviceTest,org.bolusai.next.profile.ClinicalProfileInsulinActionDeviceTest,org.bolusai.next.profile.ClinicalProfileRetentionDeviceTest,org.bolusai.next.profile.ClinicalProfileWarsawStrategyDeviceTest,org.bolusai.next.ClinicalProfileDeviceTest,org.bolusai.next.ClinicalProfileConfirmationUiDeviceTest,org.bolusai.next.ClinicalProfileUnavailabilityDeviceTest,org.bolusai.next.BolusProfileDetailsDeviceTest,org.bolusai.next.ProfileStorageGuardDeviceTest,org.bolusai.next.glucose.dexcom.DexcomBundleExtrasDeviceTest,org.bolusai.next.glucose.dexcom.storage.SqliteDexcomObservationStoreDeviceTest,org.bolusai.next.DexcomLogDiagnosticsDeviceTest,org.bolusai.next.glucose.dexcom.storage.DexcomLogIsolationDeviceTest,org.bolusai.next.glucose.dexcom.DexcomG7ReceiverDeviceTest,org.bolusai.next.doses.SqliteDoseLedgerDeviceTest,org.bolusai.next.mfp.MfpWebSessionDeviceTest,org.bolusai.next.mfp.MfpNetworkBoundaryDeviceTest,org.bolusai.next.MfpLinkDeviceTest,org.bolusai.next.ActivityDeviceTest,org.bolusai.next.meallog.SqliteMealLogDeviceTest,org.bolusai.next.doses.SqliteDualPlansDeviceTest,org.bolusai.next.FoodCatalogDeviceTest,org.bolusai.next.basal.SqliteBasalLogDeviceTest,org.bolusai.next.BasalDeviceTest,org.bolusai.next.BasalStatusDeviceTest,org.bolusai.next.alerts.SqliteGlucoseAlertStoreDeviceTest,org.bolusai.next.GlucoseAlertDeviceTest,org.bolusai.next.injection.SqliteInjectionSiteLogDeviceTest,org.bolusai.next.supplies.SqliteSupplyStoreDeviceTest,org.bolusai.next.basal.SqliteBasalReminderStoreDeviceTest,org.bolusai.next.RotationSuppliesDeviceTest,org.bolusai.next.ForecastBandDeviceTest,org.bolusai.next.forecast.SqliteOutcomeSeedStoreDeviceTest,org.bolusai.next.forecast.SqliteMealPathSeedStoreDeviceTest,org.bolusai.next.morning.SqliteMorningSummaryStoreDeviceTest,org.bolusai.next.modes.SqliteTemporaryModeStoreDeviceTest,org.bolusai.next.MorningSummaryDeviceTest,org.bolusai.next.GlucoseStatsDeviceTest,org.bolusai.next.WhatIfDeviceTest,org.bolusai.next.LocalStatusDeviceTest,org.bolusai.next.status.LocalStatusStorageDeviceTest,org.bolusai.next.IsfCheckDeviceTest,org.bolusai.next.profile.ClinicalProfilePreBolusDeviceTest,org.bolusai.next.backup.LocalBackupDeviceTest,org.bolusai.next.suggestions.SqliteIsfSuggestionStoreDeviceTest,org.bolusai.next.profile.ClinicalProfileAutosensDeviceTest,org.bolusai.next.profile.ClinicalProfileDualAutoDeviceTest,org.bolusai.next.profile.ClinicalProfileTrendRoundingDeviceTest,org.bolusai.next.profile.ClinicalProfileCarbCurveDeviceTest,org.bolusai.next.basal.SqliteBasalStatusNoticeStoreDeviceTest,org.bolusai.next.profile.ClinicalProfileBasalAdjustmentDeviceTest,org.bolusai.next.AutosensDeviceTest,org.bolusai.next.ScaleDeviceTest,org.bolusai.next.HypoFullScreenDeviceTest,org.bolusai.next.ZoneDifferenceDeviceTest,org.bolusai.next.exercise.SqliteExerciseLogDeviceTest,org.bolusai.next.ExerciseDeviceTest,org.bolusai.next.SupplyExpiryDeviceTest,org.bolusai.next.AutoBackupDeviceTest,org.bolusai.next.rescue.SqliteHypoRescueStoreDeviceTest,org.bolusai.next.RescueDeviceTest,org.bolusai.next.zone.SqlitePhoneZoneStoreDeviceTest,org.bolusai.next.PlateDeviceTest,org.bolusai.next.plate.SqlitePlateStoreDeviceTest,org.bolusai.next.ProductScanDeviceTest,org.bolusai.next.basal.SqliteBasalTripStoreDeviceTest,org.bolusai.next.BasalTripDeviceTest,org.bolusai.next.EmergencyDeviceTest `
                "$testPackage/$isolationRunner")
            $instrumentationExit = $LASTEXITCODE
            $instrumentation | Write-Output
            $instrumentationText = $instrumentation -join "`n"
            if ($instrumentationExit -ne 0 -or $instrumentationText -notmatch 'OK \([1-9]\d* tests?\)' -or
                $instrumentationText -match 'FAILURES!!!|INSTRUMENTATION_FAILED|shortMsg=|INSTRUMENTATION_STATUS_CODE: -[1-4]') {
                throw "Android sender/navigation instrumentation failed or did not complete"
            }
        }
        finally {
            $cleanupFailures = [System.Collections.Generic.List[string]]::new()
            foreach ($package in $installedTestPackages) {
                adb uninstall $package
                if ($LASTEXITCODE -ne 0) { $cleanupFailures.Add($package) }
            }
            # ADR 0035: the run stopped the app, which can leave its exit service enabled but unbound. Put it back
            # as the user had it; the script changes nothing unless Android lists the service as crashed.
            & (Join-Path $PSScriptRoot "RestoreExitWatchService.ps1")
            if ($cleanupFailures.Count -gt 0) {
                throw "Could not remove disposable test packages: $($cleanupFailures -join ', ')"
            }
        }
    }
}
finally {
    Pop-Location
}
