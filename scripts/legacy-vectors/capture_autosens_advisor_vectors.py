"""Capture Autosens advisor vectors from Legacy `api/bolus.py::check_autosens_advisor` (ADR 0071).

Read-only audit tool. The advisor is a function nested in the bolus endpoint of a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA. This script extracts its exact source with `ast`, compiles it alone
and runs it with in-memory doubles: the settings loader returns synthetic settings whose current slot has the given
ISF, `AutosensService.calculate_autosens` returns the given local ratio and reason, the database session only records
the `ParameterSuggestion` it receives, and no Telegram chat is configured, so no message is sent. Nothing touches
Legacy settings, databases, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_autosens_advisor_vectors.py <legacy-checkout> <expected-sha> > AutosensAdvisorLegacyVectors.kt
"""
import ast
import asyncio
import subprocess
import sys
import textwrap
import types
from datetime import datetime

CASES = [
    # local ratio, local reason, current ISF of the slot
    (1.0, "Normal (Ratio 1.00)", 50.0),
    (0.95, "Sensibilidad detectada (-5% conservative)", 50.0),
    (1.05, "Resistencia detectada (+5% aggressive)", 50.0),
    (1.0500000000000003, "Resistencia detectada (+5% aggressive)", 50.0),
    (0.9499999999999998, "Sensibilidad detectada (-5% conservative)", 50.0),
    (1.2, "Resistencia detectada (+20% aggressive)", 50.0),
    (0.7, "Sensibilidad detectada (-30% conservative)", 50.0),
    (1.06, "Resistencia detectada (+6% aggressive)", 5.0),
    (1.1, "Resistencia detectada (+10% aggressive)", 5.5),
    (1.1, "Resistencia detectada (+10% aggressive)", 30.0),
    (0.9, "Sensibilidad detectada (-9% conservative)", 30.0),
    (1.0732766676124, "Resistencia detectada (+7% aggressive)", 44.0),
    (1.0541181729939726, "Resistencia detectada (+5% aggressive)", 45.25),
    (1.08, "Resistencia detectada (+8% aggressive)", 6.0),
    (0.93, "Sensibilidad detectada (-6% conservative)", 7.5),
    (1.0, "Datos insuficientes", 50.0),
]


class Recorder:
    suggestions = []
    local = None


class ParameterSuggestion:
    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)
        self.id = len(Recorder.suggestions) + 1


class TaskSession:
    def __init__(self, engine):
        pass

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        return False

    def add(self, item):
        Recorder.suggestions.append(item)

    async def commit(self):
        pass

    async def refresh(self, item):
        pass


class AutosensService:
    @staticmethod
    async def calculate_autosens(u_id, session, settings, compression_config=None):
        ratio, reason = Recorder.local
        return types.SimpleNamespace(ratio=ratio, reason=reason)


def stub(name, **attributes):
    module = sys.modules.get(name) or types.ModuleType(name)
    module.__dict__.update(attributes)
    sys.modules[name] = module
    return module


def extract(checkout):
    relative = "backend/app/api/bolus.py"
    source = open(f"{checkout}/{relative}", encoding="utf-8").read()
    node = next(n for n in ast.walk(ast.parse(source)) if isinstance(n, ast.AsyncFunctionDef)
                and n.name == "check_autosens_advisor")
    lines = source.splitlines()[node.lineno - 1:node.end_lineno]
    return compile(textwrap.dedent("\n".join(lines)) + "\n", relative, "exec")


def kotlin_double(value):
    if value is None:
        return "null"
    text = repr(float(value))
    assert float(text) == float(value) and "inf" not in text and "nan" not in text
    return text


def kotlin_string(value):
    return "null" if value is None else '"' + value.replace("\\", "\\\\").replace('"', '\\"').replace("$", "\\$") + '"'


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    for name in ("app", "app.services", "app.models", "app.bot"):
        stub(name)
    config = types.SimpleNamespace(get_allowed_telegram_user_id=lambda: None)
    stub("app.core", config=config)
    stub("app.core.db", get_engine=lambda: object(), AsyncSession=TaskSession)
    current = {}

    async def get_user_settings_service(u_id, session):
        return {"settings": {}}

    def migrate(data):
        return types.SimpleNamespace(
            autosens=types.SimpleNamespace(enabled=True),
            nightscout=types.SimpleNamespace(filter_compression=False, filter_night_start_hour=23, filter_night_end_hour=7),
            cf=types.SimpleNamespace(lunch=current["isf"]))

    stub("app.services.settings_service", get_user_settings_service=get_user_settings_service)
    stub("app.services.autosens_service", AutosensService=AutosensService)
    stub("app.models.settings", UserSettings=types.SimpleNamespace(migrate=migrate))
    stub("app.models.suggestion", ParameterSuggestion=ParameterSuggestion)

    async def send_autosens_alert(**kwargs):
        raise AssertionError("no chat is configured")

    stub("app.bot.service", send_autosens_alert=send_autosens_alert, get_current_meal_slot=lambda settings: "lunch",
         _bot_app=None)
    errors = []
    namespace = {"FilterConfig": lambda **kwargs: types.SimpleNamespace(**kwargs), "datetime": datetime,
                 "logger": types.SimpleNamespace(info=lambda *a, **k: None, warning=lambda *a, **k: None,
                                                 error=lambda message, *a, **k: errors.append(message))}
    exec(extract(checkout), namespace)
    advisor = namespace["check_autosens_advisor"]

    out = print
    out("package org.bolusai.engine.autosens")
    out()
    out("// GENERATED by scripts/legacy-vectors/capture_autosens_advisor_vectors.py. Do not edit by hand.")
    out(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/api/bolus.py::check_autosens_advisor")
    out("// Synthetic local ratios, reasons and ISF. Observed behaviour, not clinical approval.")
    out()
    out("/** [direction] is null when Legacy stored no suggestion. */")
    out("internal class AutosensAdvisorVector(")
    out("    val ratio: Double, val localReason: String, val currentIsf: Double, val direction: String?,")
    out("    val suggestedIsf: Double?, val reason: String?,")
    out(")")
    out()
    out(f"internal const val AUTOSENS_ADVISOR_VECTORS_SHA: String = \"{sha}\"")
    out()
    out("internal val AUTOSENS_ADVISOR_VECTORS: List<AutosensAdvisorVector> = listOf(")
    for ratio, reason, isf in CASES:
        Recorder.suggestions.clear()
        Recorder.local = (ratio, reason)
        current["isf"] = isf
        asyncio.run(advisor("synthetic"))
        assert not errors, errors
        assert len(Recorder.suggestions) <= 1
        if Recorder.suggestions:
            s = Recorder.suggestions[0]
            assert s.parameter == "isf" and s.status == "pending" and s.evidence["current_value"] == isf
            assert s.evidence["ratio"] == ratio and s.evidence["source"] == "autosens_advisor"
            result = (f"\"{s.direction}\", {kotlin_double(s.evidence['suggested_value'])}, {kotlin_string(s.reason)}")
        else:
            result = "null, null, null"
        out(f"    AutosensAdvisorVector({kotlin_double(ratio)}, {kotlin_string(reason)}, {kotlin_double(isf)}, {result}),")
    out(")")


if __name__ == "__main__":
    main()
