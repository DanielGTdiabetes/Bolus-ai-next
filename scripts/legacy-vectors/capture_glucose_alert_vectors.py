"""Capture candidate glucose alert vectors from Legacy's glucose companion (ADR 0053).

Read-only audit tool. It loads `backend/app/services/companion_service.py` from a local, detached checkout of
`DanielGTdiabetes/bolus_ai` pinned to an exact SHA and drives it the way `bot/proactive.py::companion_check` does:
`evaluate_companion_state`, then `episodes_due_for_notification`, then `mark_episode_notified` for the first due
episode; between cycles `act_on_episode` plays the three buttons of the notice. Everything the service imports is an
inert stand-in: an in-memory session that evaluates the service's own `select(...).where(...)` filters, a Nightscout
client that returns the synthetic readings of the step (or raises for an unavailable source), a fixed active insulin
per step, settings without effect on the rules and a fixed UTC+2 zone (Europe/Madrid in October, without tzdata).
The service's `_utcnow` is replaced by a clock that starts at the step instant and advances one microsecond per read,
so that Legacy orders episodes changed later in a cycle first, as it does with its real clock. Those microseconds make
an instant exactly at a repeat or snooze boundary depend on how many reads came before it, so no step lies on one: each
is at least a minute past it. Nothing touches Legacy
settings, databases, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_glucose_alert_vectors.py <legacy-checkout> <expected-sha> > CandidateGlucoseAlertLegacyVectors.kt
"""
import asyncio
import re
import subprocess
import sys
import types
from datetime import datetime, timedelta, timezone

T0 = datetime(2026, 10, 12, 10, 0, 0, tzinfo=timezone.utc)
ZONE = timezone(timedelta(hours=2))
USER = "synthetic"
SOURCE_CAUSE = "glucose.source_unavailable"
BALANCED = dict(enabled=True, mode="balanced", quiet="23:00", quiet_end="07:00", critical=20, high=120)
ACTIVE = dict(BALANCED, mode="active")


def series(*values, step=5, end=0):
    """Readings every `step` minutes, the last one `end` minutes before the step instant."""
    n = len(values)
    return [(((n - 1 - i) * step + end) * 60, v) for i, v in enumerate(values)]


def cycle(minute, readings, iob="0", meals=(), at=None):
    return ("cycle", minute, readings, iob, list(meals), at)


def act(minute, label, action):
    return ("act", minute, label, action)


NIGHT = T0.replace(hour=23, minute=30)  # 01:30 local
AFTERNOON = T0.replace(hour=12, minute=0)  # 14:00 local

# name, preferences, steps. A cycle's readings are (seconds before the step instant, mg/dL), or None for a source that
# cannot be read; meals are (id, seconds before, grams); `at` overrides the base instant of the vector.
CASES = [
    ("stable_without_alert", BALANCED, [cycle(0, series(120, 121, 120, 119))]),
    ("hypo_at_75_is_critical_and_notified", BALANCED, [cycle(0, series(80, 78, 76, 75))]),
    ("no_hypo_at_76_flat", BALANCED, [cycle(0, series(76, 76, 76, 76))]),
    ("hypo_by_prediction_below_70", BALANCED, [cycle(0, series(100, 95, 90, 85, 80))]),
    ("prediction_at_70_is_not_low", BALANCED, [cycle(0, series(100, 95, 90))]),
    ("rise_predicted_159_5_rounds_to_160", ACTIVE, [cycle(0, [(480, 114), (0, 127)])]),
    ("rise_predicted_158_5_rounds_to_158", ACTIVE, [cycle(0, [(480, 113), (0, 126)])]),
    ("rapid_rise_is_medium_not_notified_when_balanced", BALANCED, [cycle(0, series(110, 120, 130, 140))]),
    ("rapid_drop_is_high", BALANCED, [cycle(0, series(160, 150, 140, 130))]),
    ("slope_needs_five_minutes", BALANCED, [cycle(0, [(240, 160), (0, 150)])]),
    ("sustained_high_with_active_insulin", BALANCED, [cycle(0, series(185, 190, 195, 200), iob="1.2")]),
    ("sustained_high_with_little_insulin", BALANCED, [cycle(0, series(185, 190, 195, 200), iob="0.3")]),
    ("sustained_high_insulin_at_0_5", BALANCED, [cycle(0, series(185, 190, 195, 200), iob="0.5")]),
    ("sustained_high_needs_three_of_last_four", BALANCED, [cycle(0, series(200, 170, 175, 185))]),
    ("sustained_high_needs_three_readings", BALANCED, [cycle(0, series(185, 190))]),
    ("stale_after_15_minutes_is_info", BALANCED, [cycle(0, series(120, 121, end=16))]),
    ("stale_shown_when_active", ACTIVE, [cycle(0, [(16 * 60 + 30, 120)])]),
    ("exactly_15_minutes_is_not_stale", ACTIVE, [cycle(0, series(74, end=15))]),
    ("source_unavailable_is_info", ACTIVE, [cycle(0, None)]),
    ("no_readings_resolves_everything", BALANCED, [
        cycle(0, series(74)),
        cycle(5, []),
    ]),
    ("postmeal_and_sustained_one_per_cycle", BALANCED, [
        cycle(0, series(190, 190, 190, 190), iob="0.2", meals=[("m1", 120 * 60, 40)]),
        cycle(5, series(190, 190, 190, 190), iob="0.2", meals=[("m1", 125 * 60, 40)]),
        cycle(10, series(190, 190, 190, 190), iob="0.2", meals=[("m1", 130 * 60, 40)]),
    ]),
    ("postmeal_window_edges", BALANCED, [
        cycle(0, series(181, 179, 182), meals=[("m1", 90 * 60, 15)]),
        cycle(5, series(181, 179, 182), meals=[("m1", 95 * 60, 15), ("m2", 89 * 60, 60)]),
        cycle(10, series(181, 179, 182), meals=[("m1", 240 * 60, 20)]),
        cycle(15, series(181, 179, 182), meals=[("m1", 240 * 60 + 1, 20)]),
    ]),
    ("postmeal_ignores_small_meals_and_groups", BALANCED, [
        cycle(0, series(181, 179, 182), meals=[("m1", 150 * 60, 30), ("m2", 100 * 60, 14.9),
                                              ("m3", 120 * 60, 22.4), ("m4", 120 * 60 + 20, 21.6)]),
    ]),
    ("hypo_repeats_then_recovers", BALANCED, [
        cycle(0, series(80, 74)),
        cycle(5, series(80, 74, 72)),
        cycle(21, series(74, 72, 73)),
        cycle(26, series(72, 73, 85)),
        cycle(31, series(73, 85, 92)),
        cycle(71, series(98, 101, 103)),
        cycle(76, series(101, 103, 104)),
    ]),
    ("snooze_then_due_again", BALANCED, [
        cycle(0, series(74)),
        act(1, "e1", "snooze"),
        cycle(5, series(74, 73)),
        cycle(32, series(73, 72)),
    ]),
    ("acknowledge_keeps_quiet_until_resolved", BALANCED, [
        cycle(0, series(74)),
        act(1, "e1", "acknowledge"),
        cycle(5, series(74, 73)),
        cycle(30, series(90, 100, 105)),
        cycle(35, series(100, 105, 74)),
    ]),
    ("dismiss_holds_until_resolved", BALANCED, [
        cycle(0, series(185, 190, 195), iob="1"),
        act(1, "e1", "dismiss"),
        cycle(5, series(190, 195, 200), iob="1"),
        cycle(10, series(150, 140, 135), iob="1"),
        cycle(15, series(185, 190, 195), iob="1"),
    ]),
    ("quiet_hours_hold_high_not_critical", BALANCED, [
        cycle(0, series(185, 190, 195), iob="1", at=NIGHT),
        cycle(5, series(80, 74), at=NIGHT),
    ]),
    ("quiet_hours_within_the_day", dict(BALANCED, quiet="13:00", quiet_end="15:00"), [
        cycle(0, series(185, 190, 195), iob="1", at=AFTERNOON),
    ]),
    ("quiet_mode_critical_only", dict(BALANCED, mode="quiet"), [
        cycle(0, series(185, 190, 195), iob="1"),
        cycle(5, series(80, 74)),
    ]),
    ("repeat_high_after_its_minutes", dict(BALANCED, high=10), [
        cycle(0, series(185, 190, 195), iob="1"),
        cycle(5, series(190, 195, 200), iob="1"),
        cycle(11, series(195, 200, 205), iob="1"),
    ]),
    ("disabled_resolves_and_says_nothing", dict(BALANCED), [
        cycle(0, series(74)),
        ("disable",),
        cycle(5, series(74, 72)),
    ]),
]


class Col:
    def __init__(self, name):
        self.name = name

    def __eq__(self, value):
        return lambda row: getattr(row, self.name) == value

    def __ne__(self, value):
        return lambda row: getattr(row, self.name) != value

    def __ge__(self, value):
        return lambda row: getattr(row, self.name) is not None and getattr(row, self.name) >= value

    def in_(self, values):
        values = tuple(values)
        return lambda row: getattr(row, self.name) in values

    def startswith(self, prefix, autoescape=False):
        return lambda row: str(getattr(row, self.name)).startswith(prefix)

    def desc(self):
        return self

    __hash__ = object.__hash__


EPISODE_FIELDS = ("id", "user_id", "fingerprint", "kind", "status", "severity", "title", "message", "route", "context",
                  "opened_at", "updated_at", "last_notified_at", "acknowledged_at", "snoozed_until", "resolved_at",
                  "expires_at")


class CompanionEpisode:
    created = 0

    def __init__(self, **values):
        for name in EPISODE_FIELDS:
            setattr(self, name, None)
        CompanionEpisode.created += 1
        self.id = f"e{CompanionEpisode.created}"
        for name, value in values.items():
            setattr(self, name, value)


for _name in EPISODE_FIELDS:
    setattr(CompanionEpisode, _name, Col(_name))


class CompanionPreference:
    pass


class Treatment:
    user_id = Col("user_id")
    created_at = Col("created_at")

    def __init__(self, **values):
        self.__dict__.update(values)


class Query:
    def __init__(self, model):
        self.model = model
        self.filters = []

    def where(self, *filters):
        self.filters.extend(filters)
        return self

    def order_by(self, *_):
        return self


class Scalars:
    def __init__(self, rows):
        self.rows = rows

    def all(self):
        return list(self.rows)

    def first(self):
        return self.rows[0] if self.rows else None


class Result:
    def __init__(self, rows):
        self.rows = rows

    def scalars(self):
        return Scalars(self.rows)

    def scalar_one_or_none(self):
        assert len(self.rows) <= 1
        return self.rows[0] if self.rows else None


class Session:
    def __init__(self, preference):
        self.preference = preference
        self.episodes = []
        self.treatments = []

    async def execute(self, query):
        source = self.episodes if query.model is CompanionEpisode else self.treatments
        rows = [row for row in source if all(f(row) for f in query.filters)]
        if query.model is CompanionEpisode:
            rows.sort(key=lambda row: row.fingerprint)
            rows.sort(key=lambda row: row.updated_at, reverse=True)
        else:
            rows.sort(key=lambda row: row.id)
            rows.sort(key=lambda row: row.created_at, reverse=True)
        return Result(rows)

    def add(self, row):
        self.episodes.append(row)

    async def get(self, model, key):
        assert model is CompanionPreference and key == USER
        return self.preference

    async def flush(self):
        pass

    async def commit(self):
        pass

    async def refresh(self, row):
        pass


class Clock:
    def __init__(self):
        self.base = T0
        self.reads = 0

    def set(self, instant):
        self.base = instant
        self.reads = 0

    def __call__(self):
        value = self.base + timedelta(microseconds=self.reads)
        self.reads += 1
        return value


CLOCK = Clock()
STEP = {"readings": [], "iob": 0.0}


class Entry:
    def __init__(self, date, sgv):
        self.date = date
        self.sgv = sgv
        self.direction = "Flat"


class NightscoutClient:
    def __init__(self, url, secret, timeout_seconds=None):
        pass

    async def get_sgv_range(self, start, end, count=None):
        if STEP["readings"] is None:
            raise ConnectionError("synthetic unavailable source")
        start_ms, end_ms = int(start.timestamp() * 1000), int(end.timestamp() * 1000)
        return [Entry(ms, v) for ms, v in STEP["readings"] if start_ms <= ms <= end_ms]

    async def get_recent_treatments(self, hours=None, limit=None):
        return []

    async def aclose(self):
        pass


def install_stubs():
    for name in ("app", "app.models", "app.services", "app.utils", "sqlalchemy.ext"):
        sys.modules.setdefault(name, types.ModuleType(name))

    def module(name, **attributes):
        stub = types.ModuleType(name)
        stub.__dict__.update(attributes)
        sys.modules[name] = stub

    module("sqlalchemy", select=Query, or_=lambda *filters: (lambda row: any(f(row) for f in filters)))
    module("sqlalchemy.ext.asyncio", AsyncSession=Session)
    module("app.models.companion", CompanionEpisode=CompanionEpisode, CompanionPreference=CompanionPreference)
    iob_config = types.SimpleNamespace(dia_hours=4.0, curve="bilinear", peak_minutes=75)
    module("app.models.settings", UserSettings=types.SimpleNamespace(
        migrate=lambda raw: types.SimpleNamespace(iob=iob_config)))
    module("app.models.treatment", Treatment=Treatment)
    module("app.services.iob", InsulinActionProfile=lambda **_: None,
           compute_iob=lambda now, boluses, profile: STEP["iob"])
    module("app.services.nightscout_client", NightscoutClient=NightscoutClient)

    async def ns_config(db, user_id):
        return types.SimpleNamespace(enabled=True, url="https://nightscout.invalid", api_secret="synthetic")

    async def user_settings(user_id, db):
        return {"settings": {}}

    module("app.services.nightscout_secrets_service", get_ns_config=ns_config)
    module("app.services.settings_service", get_user_settings_service=user_settings)
    module("app.utils.timezone", get_user_timezone=lambda user_id: ZONE)


def load(checkout, relative, module_name):
    loaded = types.ModuleType(module_name)
    loaded.__dict__["__name__"] = module_name
    sys.modules[module_name] = loaded
    exec(compile(open(f"{checkout}/{relative}", encoding="utf-8").read(), relative, "exec"), loaded.__dict__)
    loaded.__dict__["_utcnow"] = CLOCK
    return loaded


def ms(value):
    if value is None:
        return None
    value = value if value.tzinfo else value.replace(tzinfo=timezone.utc)
    delta = value - datetime(1970, 1, 1, tzinfo=timezone.utc)
    return (delta.days * 86_400 + delta.seconds) * 1000 + delta.microseconds // 1000


def minute_of(text):
    hours, minutes = text.split(":")
    return int(hours) * 60 + int(minutes)


def variant(row):
    if row.kind == "sustained_high":
        return "sustained_high." + row.context["correction_status"]
    if row.kind == "data_quality":
        return "data_quality.stale_cgm" if row.fingerprint.endswith(":stale_cgm") else "data_quality.source_unavailable"
    return row.kind


def fingerprint(row):
    return "data_quality:source_unavailable" if row.fingerprint == "data_quality:nightscout_unavailable" else row.fingerprint


def detail(row):
    if row.fingerprint == "data_quality:stale_cgm":
        return re.search(r"tiene (\d+) minutos", row.message).group(1)
    if row.fingerprint == "data_quality:nightscout_unavailable":
        return SOURCE_CAUSE
    return None


ROUTES = {"#/forecast": "forecast", "#/bolus": "bolus", "#/status": "diagnostics", "#/nightscout-settings": "diagnostics"}


def k_long(value):
    return "null" if value is None else f"{value}L"


def k_str(value):
    return "null" if value is None else f"\"{value}\""


def k_episodes(session, indent):
    lines = [f"{indent}listOf("]
    for row in sorted(session.episodes, key=lambda r: int(r.id[1:])):
        lines.append(
            f"{indent}    LegacyAlertRow({k_str(row.id)}, {k_str(fingerprint(row))}, {k_str(row.kind)}, "
            f"{k_str(row.severity)}, {k_str(row.status)}, {k_str(variant(row))}, {k_str(ROUTES[row.route])}, "
            f"{k_str(detail(row))}, {k_long(ms(row.opened_at))}, {k_long(ms(row.updated_at))}, "
            f"{k_long(ms(row.last_notified_at))}, {k_long(ms(row.acknowledged_at))}, {k_long(ms(row.snoozed_until))}, "
            f"{k_long(ms(row.resolved_at))}, {k_long(ms(row.expires_at))}),")
    lines.append(f"{indent})")
    return "\n".join(lines)


def text(value):
    return repr(float(value))[:-2] if repr(float(value)).endswith(".0") else repr(float(value))


async def run_case(service, preferences, steps):
    CompanionEpisode.created = 0
    preference = CompanionPreference()
    preference.user_id = USER
    preference.enabled = preferences["enabled"]
    preference.mode = preferences["mode"]
    preference.quiet_hours_start = preferences["quiet"]
    preference.quiet_hours_end = preferences["quiet_end"]
    preference.repeat_critical_minutes = preferences["critical"]
    preference.repeat_high_minutes = preferences["high"]
    session = Session(preference)
    out = []
    base = T0
    for step in steps:
        if step[0] == "disable":
            preference.enabled = False
            out.append("        LegacyAlertDisable,")
            continue
        if step[0] == "act":
            _, minute, label, action = step
            CLOCK.set(base + timedelta(minutes=minute))
            await service.act_on_episode(USER, label, action, session, snooze_minutes=30)
            out.append(f"        LegacyAlertAct({ms(base + timedelta(minutes=minute))}L, \"{label}\", \"{action}\",\n"
                       f"{k_episodes(session, '            ')}),")
            continue
        _, minute, readings, iob, meals, at = step
        if at is not None:
            base = at
        now = base + timedelta(minutes=minute)
        now_ms = ms(now)
        CLOCK.set(now)
        STEP["readings"] = None if readings is None else [(now_ms - seconds * 1000, v) for seconds, v in readings]
        STEP["iob"] = float(iob)
        session.treatments = [Treatment(id=meal_id, user_id=USER, insulin=0.0, carbs=float(grams), duration=0.0,
                                        created_at=(now - timedelta(seconds=seconds)).replace(tzinfo=None))
                              for meal_id, seconds, grams in meals]
        state = await service.evaluate_companion_state(USER, session)
        due = await service.episodes_due_for_notification(USER, session)
        notified = None
        if due:
            notified = due[0].id
            await service.mark_episode_notified(due[0], session)
        snapshot = state["snapshot"]
        local = now.astimezone(ZONE)
        given = None if readings is None else [(seconds, v) for seconds, v in readings
                                               if now_ms - 3_600_000 <= now_ms - seconds * 1000 <= now_ms]
        readings_text = "null" if given is None else \
            "listOf(" + ", ".join(f"LegacyAlertReading({s}L, {v})" for s, v in given) + ")"
        meals_text = "listOf(" + ", ".join(f"LegacyAlertMeal(\"{i}\", {s}L, \"{text(g)}\")" for i, s, g in meals) + ")"
        out.append(
            f"        LegacyAlertCycle({now_ms}L, {local.hour * 3600 + local.minute * 60 + local.second}, {readings_text},\n"
            f"            \"{text(iob)}\", {meals_text},\n"
            f"            \"{snapshot['state']}\", {snapshot['current_bg'] if snapshot['current_bg'] is not None else 'null'}, "
            f"{snapshot['predicted_20m'] if snapshot['predicted_20m'] is not None else 'null'}, {k_str(notified)},\n"
            f"{k_episodes(session, '            ')}),")
    return out


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    install_stubs()
    service = load(checkout, "backend/app/services/companion_service.py", "app.services.companion_service")
    print("package org.bolusai.engine.alerts")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_glucose_alert_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/services/companion_service.py")
    print("// driven as bot/proactive.py::companion_check: evaluate, due episodes, first one notified; act_on_episode between")
    print("// cycles. Synthetic readings, meals and active insulin; fixed UTC+2 zone. Observed behaviour, not clinical approval.")
    print()
    print("internal class LegacyAlertReading(val secondsBefore: Long, val mgDl: Int)")
    print("internal class LegacyAlertMeal(val id: String, val secondsBefore: Long, val grams: String)")
    print("internal class LegacyAlertRow(val id: String, val fingerprint: String, val kind: String, val severity: String,")
    print("    val status: String, val variant: String, val route: String, val detail: String?, val openedAt: Long?,")
    print("    val updatedAt: Long?, val lastNotifiedAt: Long?, val acknowledgedAt: Long?, val snoozedUntil: Long?,")
    print("    val resolvedAt: Long?, val expiresAt: Long?)")
    print("internal sealed interface LegacyAlertStep")
    print("/** [readings] is null for a source that cannot be read. [notified] is the id of the episode sent, if any. */")
    print("internal class LegacyAlertCycle(val atMs: Long, val localSecondOfDay: Int, val readings: List<LegacyAlertReading>?,")
    print("    val iob: String, val meals: List<LegacyAlertMeal>, val state: String, val current: Int?, val predicted: Int?,")
    print("    val notified: String?, val episodes: List<LegacyAlertRow>) : LegacyAlertStep")
    print("internal class LegacyAlertAct(val atMs: Long, val episodeId: String, val action: String,")
    print("    val episodes: List<LegacyAlertRow>) : LegacyAlertStep")
    print("/** The preference `enabled` is switched off from here on. */")
    print("internal object LegacyAlertDisable : LegacyAlertStep")
    print("internal class LegacyAlertPreferences(val enabled: Boolean, val mode: String, val quietStartMinute: Int,")
    print("    val quietEndMinute: Int, val repeatCriticalMinutes: Int, val repeatHighMinutes: Int)")
    print("internal class LegacyAlertVector(val name: String, val preferences: LegacyAlertPreferences,")
    print("    val steps: List<LegacyAlertStep>)")
    print()
    print(f"internal const val LEGACY_ALERT_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val LEGACY_ALERT_VECTORS: List<LegacyAlertVector> = listOf(")
    for name, preferences, steps in CASES:
        lines = asyncio.run(run_case(service, preferences, steps))
        print(f"    LegacyAlertVector(\"{name}\", LegacyAlertPreferences({str(preferences['enabled']).lower()}, "
              f"\"{preferences['mode']}\", {minute_of(preferences['quiet'])}, {minute_of(preferences['quiet_end'])}, "
              f"{preferences['critical']}, {preferences['high']}), listOf(")
        for line in lines:
            print(line)
        print("    )),")
    print(")")


if __name__ == "__main__":
    main()
