-- Forecast backtest against the owner's real history (LF-015 review, 2026-12-03).
--
-- Read-only: SELECT statements only, meant to run inside the Legacy database container with
--   PGOPTIONS='-c default_transaction_read_only=on -c statement_timeout=120000'
--   psql -X -A -t -P pager=off -v since="'2026-11-13'" -v dia_scale=<dia_minutes/300> -f forecast_backtest.sql </dev/null
-- Always without a terminal and with the pager off, or psql waits for a pager and hangs.
-- Needs the owner's explicit authorisation each time. Everything is computed inside the database and only the
-- aggregate rows below leave it: no reading, treatment, note or setting is exported. Never commit an output that
-- holds anything but these aggregates.
--
-- This file is the consolidated, parameterised form of the queries. The run of 2026-12-03 used equivalent
-- statements passed inline (`psql -c`) with the values fixed; this exact file has not been executed yet, so check
-- its first run against the published aggregates. The Warsaw variant of that run (carbs plus fat/protein
-- equivalents with the settings' factor) is not included: it did not change any figure.
--
-- `dia_scale` stretches Legacy's Fiasp activity table (curves.py, 0-300 min) to the insulin duration of the
-- settings; it is passed in so that no real setting is written here. Results: section 7 of
-- docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md. Observed behaviour, not a clinical rule.

-- 1. Legacy's own stored forecast (ml_training_data_v2.baseline_bg_*) against what glucose did, and against
--    "glucose stays as it is". Row h = 0 checks the time alignment of both tables.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl) v
  FROM glucose_readings WHERE measured_at >= :since GROUP BY 1),
f AS (
  SELECT floor(extract(epoch FROM feature_time AT TIME ZONE 'UTC') / 300)::bigint b, *
  FROM ml_training_data_v2 WHERE bg_mgdl IS NOT NULL AND NOT flag_bg_stale),
x AS (
  SELECT h.h, f.bg_mgdl bg0, g.v a,
         CASE h.h WHEN 0 THEN f.bg_mgdl WHEN 30 THEN baseline_bg_30m WHEN 60 THEN baseline_bg_60m
                  WHEN 120 THEN baseline_bg_120m ELSE baseline_bg_240m END p,
         CASE WHEN bolus_total_3h > 0 OR carbs_total_3h > 0 THEN 'ev3h' ELSE 'quiet' END ev
  FROM f CROSS JOIN (VALUES (0), (30), (60), (120), (240)) h(h) JOIN g ON g.b = f.b + h.h / 5)
SELECT h, coalesce(ev, 'ALL') context, count(*) n,
       round(avg(abs(p - a))) mae_legacy, round(avg(abs(bg0 - a))) mae_persist, round(avg(p - a)) bias_legacy,
       round(percentile_cont(0.9) WITHIN GROUP (ORDER BY abs(p - a))) p90_legacy,
       round(percentile_cont(0.9) WITHIN GROUP (ORDER BY abs(bg0 - a))) p90_persist,
       round(100.0 * avg((p < 70 AND a >= 70)::int), 1) false_low_pct,
       round(100.0 * avg((a < 70 AND p >= 70)::int), 1) missed_low_pct,
       round(100.0 * avg((a < 70)::int), 1) actual_low_pct,
       round(100.0 * avg((p <= 20.5)::int), 1) floor20_pct
FROM x WHERE p IS NOT NULL GROUP BY h, ROLLUP(ev) ORDER BY 1, 2;

-- 2. Candidate core models, rebuilt in SQL with the parameters Legacy stored at each moment (active_params):
--    glucose now - insulin effect + carb effect, with carbs absorbed linearly over 4 h (Legacy's COB rule) or with
--    Legacy's "med" curve (0.7; 45; 90, scaled by absorption/180), with and without the trend term, plus the
--    "bolus-neutral" variant (carbs set to what the bolus covers) that isolates the shape of the curve.
--    Simplifications against Legacy's engine: no fat modulation of the carb curve, no mid-step evaluation.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT floor(300 * :dia_scale)::int dia),
act AS (
  SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / :dia_scale) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
             WHERE (m / :dia_scale) >= p0.t AND (m / :dia_scale) < p1.t) a
  FROM lim, generate_series(0, lim.dia - 1) m),
cdf AS MATERIALIZED (
  SELECT m, coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER () c
  FROM act),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl) v
  FROM glucose_readings WHERE measured_at >= :since GROUP BY 1),
ev AS MATERIALIZED (
  SELECT created_at AT TIME ZONE 'UTC' ts, coalesce(insulin, 0) u, coalesce(carbs, 0) cg
  FROM treatments WHERE created_at >= :since),
f AS MATERIALIZED (
  SELECT floor(extract(epoch FROM feature_time AT TIME ZONE 'UTC') / 300)::bigint b,
         feature_time AT TIME ZONE 'UTC' ts, bg_mgdl bg0,
         (active_params::jsonb ->> 'isf')::float isf, (active_params::jsonb ->> 'icr')::float icr,
         (active_params::jsonb ->> 'absorption_minutes')::float / 180.0 s
  FROM ml_training_data_v2 WHERE bg_mgdl IS NOT NULL AND NOT flag_bg_stale),
hh(h) AS (VALUES (5), (30), (60), (120), (240)),
k AS (
  SELECT f.b, hh.h, f.s, ev.u, ev.cg, CASE WHEN ev.u > 0 AND ev.cg > 0 THEN ev.u * f.icr ELSE ev.cg END cn,
         extract(epoch FROM f.ts - ev.ts) / 60.0 e0, extract(epoch FROM f.ts - ev.ts) / 60.0 + hh.h e1
  FROM f CROSS JOIN hh LEFT JOIN ev ON ev.ts <= f.ts AND ev.ts > f.ts - interval '8 hours'),
c AS MATERIALIZED (
  SELECT b, h, min(e0) last_e,
         coalesce(sum(u * ((CASE WHEN e1 >= (SELECT dia FROM lim) THEN 1 ELSE (SELECT c FROM cdf WHERE m = floor(e1)::int) END)
                         - (CASE WHEN e0 >= (SELECT dia FROM lim) THEN 1 ELSE (SELECT c FROM cdf WHERE m = floor(e0)::int) END))), 0) ins,
         coalesce(sum(cg * (least(1, e1 / 240.0) - least(1, e0 / 240.0))), 0) cl,
         coalesce(sum(cn * (least(1, e1 / 240.0) - least(1, e0 / 240.0))), 0) nl,
         coalesce(sum(cg * ((0.7 * (1 - exp(-e1 / (45 * s)) * (1 + e1 / (45 * s))) + 0.3 * (1 - exp(-e1 / (90 * s)) * (1 + e1 / (90 * s))))
                          - (0.7 * (1 - exp(-e0 / (45 * s)) * (1 + e0 / (45 * s))) + 0.3 * (1 - exp(-e0 / (90 * s)) * (1 + e0 / (90 * s)))))), 0) cm
  FROM k GROUP BY b, h),
m AS (
  SELECT CASE WHEN c.last_e <= 15 THEN '1_just' WHEN c.last_e <= 180 THEN '2_ev3h' ELSE '3_quiet' END ctx,
         c.h, f.bg0, a.v a,
         f.bg0 - f.isf * c.ins + f.isf / f.icr * c.cl lin,
         f.bg0 - f.isf * c.ins + f.isf / f.icr * c.cm med,
         f.bg0 - f.isf * c.ins + f.isf / f.icr * c.nl neutral,
         (-f.isf * c5.ins + f.isf / f.icr * c5.cl) / 5.0 slope_lin,
         greatest(-1.5, least(1.5, (f.bg0 - g3.v) / 15.0)) trend,
         30 * (1 - exp(-c.h / 30.0)) fade
  FROM f JOIN c ON c.b = f.b AND c.h > 5 JOIN c c5 ON c5.b = f.b AND c5.h = 5
         JOIN g a ON a.b = f.b + c.h / 5 JOIN g g3 ON g3.b = f.b - 3)
SELECT h, coalesce(ctx, 'ALL') context, count(*) n,
       round(avg(abs(bg0 - a))) mae_persist, round(avg(abs(bg0 + trend * fade - a))) mae_trend_only,
       round(avg(abs(lin - a))) mae_lin, round(avg(abs(med - a))) mae_med, round(avg(abs(neutral - a))) mae_neutral,
       round(avg(abs(lin + greatest(-3.5, least(3.5, trend - slope_lin)) * fade - a))) mae_lin_trend,
       round(avg(lin - a)) bias_lin, round(avg(med - a)) bias_med,
       round(100.0 * avg((lin < 70 AND a >= 70)::int), 1) false_low_lin_pct,
       round(100.0 * avg((med < 70 AND a >= 70)::int), 1) false_low_med_pct,
       round(percentile_cont(0.1) WITHIN GROUP (ORDER BY a - bg0)) real_change_p10,
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY a - bg0)) real_change_p50,
       round(percentile_cont(0.9) WITHIN GROUP (ORDER BY a - bg0)) real_change_p90
FROM m GROUP BY h, ROLLUP(ctx) ORDER BY 1, 2;
