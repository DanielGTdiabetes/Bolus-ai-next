"""Capture the glucose statistics vectors of the bot's `/stats` from Legacy (ADR 0060).

Read-only audit tool. From a local, detached checkout of `DanielGTdiabetes/bolus_ai` pinned to an exact SHA it takes,
with `ast`, the exact source of:

- `backend/app/bot/tools.py::NightscoutStats`, `::ToolError` and `::get_nightscout_stats`;
- `backend/app/bot/service.py::tool_wrapper_stats` (the `/stats [hours]` command);
- the f-string with which `backend/app/bot/service.py::_exec_tool` writes the reply of `get_nightscout_stats`;

and runs them over inert stand-ins: pydantic's `BaseModel` keeps class defaults and keyword values, the clock is fixed,
and the Nightscout client returns the synthetic entries of the case and records the window it was asked for. Nothing
touches Legacy settings, databases, Nightscout, Telegram, networks or files.

Usage (run with `python3 -I` from outside the checkout):
    python3 -I capture_glucose_stats_vectors.py <legacy-checkout> <expected-sha> > GlucoseStatsLegacyVectors.kt
"""
import ast
import asyncio
import subprocess
import sys
from datetime import datetime, timedelta, timezone

NOW = datetime(2026, 10, 12, 10, 0, 0, tzinfo=timezone.utc)

# name, range_hours, entries (mg/dL, or None for an entry without `sgv`) in the order Nightscout returns them
STATS_CASES = [
    ("no_entries", 24, []),
    ("only_entries_without_sgv", 24, [None, None]),
    ("one_reading", 24, [123]),
    ("range_edges_70_and_180_are_in_range", 24, [69, 70, 180, 181]),
    ("low_is_below_70_and_high_is_above_250", 24, [69, 70, 250, 251]),
    ("entries_without_sgv_are_skipped", 24, [100, None, 200]),
    ("two_thirds_in_range", 24, [100, 150, 200]),
    ("one_third_in_range", 24, [60, 150, 260]),
    ("tir_6_25_rounds_to_even_6_2", 24, [100] + [200] * 15),
    ("tir_18_75_rounds_to_even_18_8", 24, [100] * 3 + [200] * 13),
    ("tir_62_5_keeps_one_decimal", 24, [100] * 5 + [200] * 3),
    ("tir_one_seventh", 24, [100] + [200] * 6),
    ("mean_120_5_rounds_to_even_120", 24, [120, 121]),
    ("mean_121_5_rounds_to_even_122", 24, [121, 122]),
    ("mean_rounds_down_below_half", 24, [100, 100, 101]),
    ("mean_rounds_up_above_half", 24, [100, 101, 101]),
    ("all_low", 24, [55, 60, 65]),
    ("all_very_high", 24, [260, 300, 400]),
    ("repeated_values_count_each_time", 24, [150, 150, 150, 40]),
    ("sensor_extremes", 24, [40, 400]),
    ("a_day_of_readings", 24, [70 + (i * 37) % 260 for i in range(288)]),
    ("night_window_of_the_prompt", 9, [90, 95, 100, 68]),
    ("week_window", 168, [140, 160, 180, 200]),
]

# arguments of `/stats`
COMMAND_CASES = [[], ["24"], ["9"], ["168"], ["abc"], ["2.5"], ["0"], ["-5"], ["48", "x"]]


class Model:
    """Stand-in for pydantic's BaseModel: class attributes are the defaults, keyword arguments the values."""

    def __init__(self, **kwargs):
        self.__dict__.update(kwargs)


class FixedDatetime(datetime):
    @classmethod
    def now(cls, tz=None):
        return NOW if tz is not None else NOW.replace(tzinfo=None)


class NightscoutError(Exception):
    pass


class Entry:
    def __init__(self, sgv):
        self.sgv = sgv


class Client:
    """Synthetic Nightscout client: records the requested window and returns the entries of the case."""

    def __init__(self, entries):
        self.entries = entries
        self.requests = []

    async def get_sgv_range(self, start, end, count=288):
        self.requests.append((start, end, count))
        return [Entry(v) for v in self.entries]

    async def aclose(self):
        pass


def source_nodes(path, wanted):
    tree = ast.parse(open(path, encoding="utf-8").read(), path)
    return tree, {node.name: node for node in tree.body if getattr(node, "name", None) in wanted}


def load_tools(checkout):
    path = f"{checkout}/backend/app/bot/tools.py"
    tree, nodes = source_nodes(path, {"NightscoutStats", "ToolError", "get_nightscout_stats"})
    module = ast.Module(body=[nodes["ToolError"], nodes["NightscoutStats"], nodes["get_nightscout_stats"]], type_ignores=[])
    code = compile(module, path, "exec", flags=__import__("__future__").annotations.compiler_flag, dont_inherit=True)
    namespace = {"BaseModel": Model, "datetime": FixedDatetime, "timedelta": timedelta, "timezone": timezone,
                 "NightscoutError": NightscoutError}
    exec(code, namespace)
    return namespace


def reply_expression(checkout):
    """The f-string `_exec_tool` assigns to `text` for `get_nightscout_stats`."""
    path = f"{checkout}/backend/app/bot/service.py"
    tree = ast.parse(open(path, encoding="utf-8").read(), path)
    for node in ast.walk(tree):
        if isinstance(node, ast.If) and isinstance(node.test, ast.Compare) and \
                isinstance(node.test.comparators[0], ast.Constant) and \
                node.test.comparators[0].value == "get_nightscout_stats":
            assign = node.body[0]
            assert isinstance(assign, ast.Assign) and assign.targets[0].id == "text"
            return compile(ast.Expression(body=assign.value), path, "eval")
    raise SystemExit("reply of get_nightscout_stats not found in service.py")


def load_command(checkout):
    path = f"{checkout}/backend/app/bot/service.py"
    _, nodes = source_nodes(path, {"tool_wrapper_stats"})
    module = ast.Module(body=[nodes["tool_wrapper_stats"]], type_ignores=[])
    code = compile(module, path, "exec", flags=__import__("__future__").annotations.compiler_flag, dont_inherit=True)
    calls = []

    async def check_auth(_update, _context):
        return True

    async def exec_tool(_update, _context, name, args):
        calls.append((name, args))

    async def reply_text(*_args, **_kwargs):
        raise AssertionError("unexpected reply")

    namespace = {"_check_auth": check_auth, "_exec_tool": exec_tool, "reply_text": reply_text}
    exec(code, namespace)
    return namespace["tool_wrapper_stats"], calls


def run_stats(tools, hours, entries):
    client = Client(entries)

    async def settings():
        return object()

    tools["_load_user_settings"] = settings
    tools["_build_ns_client"] = lambda _settings: client
    result = asyncio.run(tools["get_nightscout_stats"](range_hours=hours))
    assert len(client.requests) == 1
    return result, client.requests[0]


def kotlin_string(value):
    return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("$", "\\$") + "\""


def optional(value, render):
    return "null" if value is None else render(value)


def double(value):
    return repr(float(value))


def main():
    sys.stdout.reconfigure(encoding="utf-8", newline="\n")
    checkout, expected_sha = sys.argv[1], sys.argv[2]
    sha = subprocess.check_output(["git", "-C", checkout, "rev-parse", "HEAD"], text=True).strip()
    if sha != expected_sha:
        raise SystemExit(f"Legacy checkout is at {sha}, expected {expected_sha}")
    tools = load_tools(checkout)
    reply = reply_expression(checkout)
    command, calls = load_command(checkout)
    print("package org.bolusai.dexcomg7")
    print()
    print("// GENERATED by scripts/legacy-vectors/capture_glucose_stats_vectors.py. Do not edit by hand.")
    print(f"// Source: DanielGTdiabetes/bolus_ai@{sha} backend/app/bot/tools.py::get_nightscout_stats and")
    print("// ::NightscoutStats, and backend/app/bot/service.py::tool_wrapper_stats and the reply of ::_exec_tool.")
    print(f"// Synthetic Nightscout entries; the clock is fixed at {NOW.isoformat()}. Legacy's own range literals")
    print("// (70, 180 and 250 mg/dL) are part of its code, not of these inputs. Observed behaviour, not clinical approval.")
    print()
    print("internal class GlucoseStatsLegacyVector(")
    print("    val name: String,")
    print("    val rangeHours: Int,")
    print("    /** Entries in the order Nightscout returns them; null is an entry without `sgv`. */")
    print("    val entries: List<Int?>,")
    print("    /** The window Legacy asks Nightscout for: start and end before the clock, in ms, and the entry limit. */")
    print("    val requestStartBeforeNowMs: Long, val requestEndBeforeNowMs: Long, val requestCount: Int,")
    print("    val quality: String, val sampleSize: Int, val avgBg: Double?, val tirPct: Double?, val lows: Int,")
    print("    val highs: Int, val minBg: Int?, val maxBg: Int?,")
    print("    /** What the bot answers to `/stats`. */")
    print("    val reply: String,")
    print(")")
    print()
    print("internal class GlucoseStatsCommandVector(val args: List<String>, val rangeHours: Int)")
    print()
    print(f"internal const val GLUCOSE_STATS_VECTORS_SHA: String = \"{sha}\"")
    print()
    print("internal val GLUCOSE_STATS_VECTORS: List<GlucoseStatsLegacyVector> = listOf(")
    for name, hours, entries in STATS_CASES:
        result, (start, end, count) = run_stats(tools, hours, entries)
        assert type(result).__name__ == "NightscoutStats", result
        text = eval(reply, {"res": result, "args": {"range_hours": hours}})
        start_ms = round((NOW - start).total_seconds() * 1000)
        end_ms = round((NOW - end).total_seconds() * 1000)
        print(f"    GlucoseStatsLegacyVector(\"{name}\", {hours},")
        print("        listOf(" + ", ".join("null" if v is None else str(v) for v in entries) + "),")
        print(f"        {start_ms}L, {end_ms}L, {count},")
        print(f"        \"{result.quality}\", {result.sample_size}, {optional(result.avg_bg, double)}, "
              f"{optional(result.tir_pct, double)}, {result.lows}, {result.highs}, "
              f"{optional(result.min_bg_val, lambda v: str(int(v)))}, {optional(result.max_bg_val, lambda v: str(int(v)))},")
        print(f"        {kotlin_string(text)}),")
    print(")")
    print()
    print("internal val GLUCOSE_STATS_COMMAND_VECTORS: List<GlucoseStatsCommandVector> = listOf(")
    for args in COMMAND_CASES:
        calls.clear()
        context = type("Context", (), {"args": list(args)})()
        asyncio.run(command(object(), context))
        assert len(calls) == 1 and calls[0][0] == "get_nightscout_stats", calls
        hours = calls[0][1]["range_hours"]
        print("    GlucoseStatsCommandVector(listOf(" + ", ".join(kotlin_string(a) for a in args) + f"), {hours}),")
    print(")")


if __name__ == "__main__":
    main()
