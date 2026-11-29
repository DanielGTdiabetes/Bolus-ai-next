# ADR 0035, "Servicio activado que el sistema no tiene en marcha".
#
# Installing and instrumenting Next stop the app, and Android then keeps its exit service enabled in the accessibility
# settings but unbound ("Crashed services") until it is switched off and on. This script does that switch through adb,
# the same change the user makes by hand, with the owner's permission of 2026-11-29 for his own phone.
#
# - It acts only when the service is already enabled by the user AND Android lists it as crashed.
# - It never enables a service the user has not enabled, and leaves every other accessibility service as it was.
# - It says what it found. When the service is still not running afterwards it warns; it does not fail the caller.
#
# Run it after a device run, and again a few seconds after any later step that restarts the app.
param([int]$SettleSeconds = 4)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$names = @("org.bolusai.next/org.bolusai.next.mfp.MfpExitWatchService", "org.bolusai.next/.mfp.MfpExitWatchService")

function Get-EnabledAccessibilityServices {
    $value = ((adb shell settings get secure enabled_accessibility_services) -join "").Trim()
    if ($value -eq "null") { "" } else { $value }
}

function Test-ExitWatchCrashed {
    $line = @(adb shell dumpsys accessibility | Where-Object { $_ -match 'Crashed services:' }) -join " "
    @($names | Where-Object { $line.Contains($_) }).Count -gt 0
}

$enabled = Get-EnabledAccessibilityServices
if (@($enabled -split ':' | Where-Object { $names -contains $_ }).Count -eq 0) {
    Write-Output "Exit service of Next: not enabled by the user; nothing changed"
    return
}
if (-not (Test-ExitWatchCrashed)) {
    Write-Output "Exit service of Next: enabled and not listed as crashed; nothing changed"
    return
}
if ($enabled -notmatch '^[A-Za-z0-9_.:/$]+$') {
    Write-Warning "Exit service of Next is not running and the accessibility setting has an unexpected form; switch it off and on by hand (mfp.exit.watch_not_running)"
    return
}

$others = @($enabled -split ':' | Where-Object { $_ -and $names -notcontains $_ }) -join ':'
if ($others) {
    adb shell settings put secure enabled_accessibility_services $others
}
else {
    adb shell settings delete secure enabled_accessibility_services | Out-Null
}
Start-Sleep -Seconds 2
adb shell settings put secure enabled_accessibility_services $enabled
Start-Sleep -Seconds $SettleSeconds

if ((Get-EnabledAccessibilityServices) -ne $enabled) {
    Write-Warning "The accessibility setting did not come back as it was; check Ajustes > Accesibilidad on the phone"
}
elseif (Test-ExitWatchCrashed) {
    Write-Warning "The exit service of Next is enabled but Android does not run it; switch it off and on in the accessibility settings (mfp.exit.watch_not_running)"
}
else {
    Write-Output "Exit service of Next: switched off and on; Android no longer lists it as crashed"
}
