"""Reproduce every committed Legacy vector file from the pinned Legacy SHA (ADR 0024, ADR 0026, LF-015 audit).

Read-only. It fetches exactly one commit of the public `DanielGTdiabetes/bolus_ai` repository into a new temporary
directory, checks that the commit is the SHA pinned in the engine and in each generated file, runs each capture
script with `python -I` from outside the checkout and compares the output byte for byte with the committed file. It
never pushes, never runs Legacy services and deletes the temporary checkout afterwards.

Audit-only vectors (the Legacy forecast, LF-015) have no engine rules in Next: their SHA is the one written in the
generated file itself.

Usage (from any directory):
    python3 -I scripts/legacy-vectors/verify_legacy_vectors.py
"""
import pathlib
import re
import shutil
import subprocess
import sys
import tempfile

LEGACY_URL = "https://github.com/DanielGTdiabetes/bolus_ai.git"
REPOSITORY = pathlib.Path(__file__).resolve().parents[2]
ENGINE = REPOSITORY / "shared/bolus-engine/src"
CAPTURES = [
    (
        "capture_candidate_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_nutrition_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateNutritionLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_exercise_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateExerciseLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_iob_ceiling_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateIobCeilingLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_dual_delivery_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateDualDeliveryLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_dual_plan_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/DualSplitLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/DualSplit.kt",
    ),
    (
        "capture_no_glucose_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateNoGlucoseLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_iob_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/iob/CandidateIobLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/iob/CandidateIob.kt",
    ),
    (
        "capture_cob_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/cob/CandidateCobLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/cob/CandidateCob.kt",
    ),
    (
        "capture_cob_curve_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/cob/CandidateCobCurveLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/cob/CandidateCob.kt",
    ),
    (
        "capture_injection_rotation_vectors.py",
        REPOSITORY / "shared/injection-sites/src/commonTest/kotlin/org/bolusai/injection/InjectionRotationLegacyVectors.kt",
        REPOSITORY / "shared/injection-sites/src/commonMain/kotlin/org/bolusai/injection/InjectionSites.kt",
    ),
    (
        "capture_basal_change_vectors.py",
        REPOSITORY / "shared/basal-log/src/commonTest/kotlin/org/bolusai/basal/BasalChangeLegacyVectors.kt",
        REPOSITORY / "shared/basal-log/src/commonMain/kotlin/org/bolusai/basal/BasalChangeEvaluation.kt",
    ),
    (
        "capture_glucose_alert_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/alerts/CandidateGlucoseAlertLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/alerts/CandidateGlucoseAlerts.kt",
    ),
    (
        "capture_basal_status_vectors.py",
        REPOSITORY / "shared/basal-log/src/commonTest/kotlin/org/bolusai/basal/BasalStatusLegacyVectors.kt",
        REPOSITORY / "shared/basal-log/src/commonMain/kotlin/org/bolusai/basal/BasalStatus.kt",
    ),
    (
        "capture_isf_check_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/isfcheck/IsfCheckLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/isfcheck/IsfCheck.kt",
    ),
    (
        "capture_isf_suggestion_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/isfcheck/IsfSuggestionLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/isfcheck/IsfSuggestions.kt",
    ),
    (
        "capture_glucose_stats_vectors.py",
        REPOSITORY / "shared/dexcom-g7-payload/src/commonTest/kotlin/org/bolusai/dexcomg7/GlucoseStatsLegacyVectors.kt",
        REPOSITORY / "shared/dexcom-g7-payload/src/commonMain/kotlin/org/bolusai/dexcomg7/GlucoseStatistics.kt",
    ),
    (
        "capture_meal_coverage_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/coverage/MealCoverageLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/coverage/CandidateMealCoverage.kt",
    ),
    (
        "capture_pre_bolus_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/prebolus/PreBolusLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/prebolus/CandidatePreBolusWait.kt",
    ),
    (
        "capture_activity_curve_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/autosens/ActivityCurveLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/autosens/LocalAutosens.kt",
    ),
    (
        "capture_autosens_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/autosens/LocalAutosensLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/autosens/LocalAutosens.kt",
    ),
    (
        "capture_dynamic_isf_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/autosens/DynamicIsfLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/autosens/DynamicIsf.kt",
    ),
    (
        "capture_hybrid_autosens_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/autosens/HybridAutosensLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/autosens/HybridAutosens.kt",
    ),
    (
        "capture_autosens_advisor_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/autosens/AutosensAdvisorLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/autosens/AutosensAdvisor.kt",
    ),
    (
        "capture_autosens_bolus_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateAutosensLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/CandidateEngine.kt",
    ),
    (
        "capture_trend_rounding_vectors.py",
        ENGINE / "commonTest/kotlin/org/bolusai/engine/candidate/CandidateTrendRoundingLegacyVectors.kt",
        ENGINE / "commonMain/kotlin/org/bolusai/engine/candidate/TrendRounding.kt",
    ),
    (
        "capture_forecast_vectors.py",
        REPOSITORY / "docs/audit/vectors/legacy-forecast-vectors.json",
        None,
    ),
]
PINNED = re.compile(r'LEGACY_SHA: String = "([0-9a-f]{40})"')
SOURCE = re.compile(r"^// Source: DanielGTdiabetes/bolus_ai@([0-9a-f]{40}) ", re.MULTILINE)
AUDIT_SOURCE = re.compile(r'^  "legacy_sha": "([0-9a-f]{40})",$', re.MULTILINE)


def git(*args, cwd=None):
    subprocess.run(["git", *args], cwd=cwd, check=True, stdout=subprocess.DEVNULL)


def pinned_sha(rules, generated):
    if rules is None:
        audit_match = AUDIT_SOURCE.search(generated.read_text(encoding="utf-8"))
        if not audit_match:
            raise SystemExit(f"Pinned Legacy SHA not found in {generated.name}")
        return audit_match.group(1)
    rules_match = PINNED.search(rules.read_text(encoding="utf-8"))
    source_match = SOURCE.search(generated.read_text(encoding="utf-8"))
    if not rules_match or not source_match:
        raise SystemExit(f"Pinned Legacy SHA not found in {rules.name} or {generated.name}")
    if rules_match.group(1) != source_match.group(1):
        raise SystemExit(f"{generated.name} was captured at {source_match.group(1)}, engine pins {rules_match.group(1)}")
    return rules_match.group(1)


def main():
    failures = []
    shas = {pinned_sha(rules, generated) for _, generated, rules in CAPTURES}
    workspace = pathlib.Path(tempfile.mkdtemp(prefix="bolus-legacy-vectors-"))
    try:
        for sha in sorted(shas):
            checkout = workspace / sha
            checkout.mkdir()
            git("init", "-q", cwd=checkout)
            git("remote", "add", "origin", LEGACY_URL, cwd=checkout)
            git("remote", "set-url", "--push", "origin", "no-push", cwd=checkout)
            git("fetch", "-q", "--depth", "1", "origin", sha, cwd=checkout)
            git("checkout", "-q", "--detach", "FETCH_HEAD", cwd=checkout)
        for script, generated, rules in CAPTURES:
            sha = pinned_sha(rules, generated)
            result = subprocess.run(
                [sys.executable, "-I", str(REPOSITORY / "scripts/legacy-vectors" / script), str(workspace / sha), sha],
                cwd=workspace, capture_output=True, text=True, encoding="utf-8",
            )
            if result.returncode != 0:
                failures.append(f"{script} failed at {sha} (exit {result.returncode}):\n{result.stderr}")
                continue
            committed = generated.read_text(encoding="utf-8").replace("\r\n", "\n")
            if result.stdout.replace("\r\n", "\n") != committed:
                failures.append(f"{generated.relative_to(REPOSITORY)} differs from {script} at {sha}")
            else:
                print(f"Legacy vectors reproduced: {generated.name} from {script} at {sha}")
    finally:
        shutil.rmtree(workspace, ignore_errors=True)
    if failures:
        raise SystemExit("\n".join(failures))


if __name__ == "__main__":
    main()
