-- Personal glucose-change models against the owner's real history (LF-015, measurement of 2026-12-05).
--
-- Read-only: SELECT statements only, meant to run inside the Legacy database container with
--   PGOPTIONS='-c default_transaction_read_only=on -c statement_timeout=120000'
--   psql -X -A -t -P pager=off -v split="'2026-11-06 00:00+00'" -v models="<rows>" -v pair="<rows>" \
--        -f forecast_personal_model.sql </dev/null
-- Always without a terminal and with the pager off, or psql waits for a pager and hangs.
-- Needs the owner's explicit authorisation each time. Everything is computed inside the database and only the
-- aggregate rows below leave it: no reading, treatment, note or setting is exported. Never commit an output of
-- this file, nor the coefficients fitted from it.
--
-- This file is the consolidated, parameterised form of the queries. The run of 2026-12-05 used equivalent
-- statements passed inline (through an environment variable and `psql -c`) with the values fixed; this exact
-- file has not been executed yet, so check its first run against the published aggregates.
--
--   :split   instant that separates the fitted period (before) from the measured one (from it on)
--   :models  rows `('<model>',<h>,ARRAY[intercept,c1..c9])` printed by forecast_personal_fit.py from statement 1
--   :pair    rows `(<h>,ARRAY[intercept,c1..c3],ARRAY[intercept,c1..c7])` with models B and E of each horizon
--
-- Features of a point (one accepted reading per five minutes that has readings 15 and 30 min before):
--   1 glucose - 120 (a technical centre, the fit has an intercept)   2 and 3 change in the last 15 and 30 min
--   4 insulin acting and 5 carbs absorbed from the point to the horizon, from what was logged up to the point
--   6 insulin that acted and 7 carbs absorbed in the 30 min before   8 and 9 sine and cosine of the local hour
--   10 change of glucose at the horizon (the target)
-- Insulin follows Legacy's Fiasp activity table (curves.py, 0-300 min) stretched to the insulin duration of the
-- latest stored settings, read inside the database and never printed; carbs are absorbed linearly over 4 h
-- (Legacy's COB rule). Same simplifications as forecast_backtest.sql. Results:
-- docs/audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md. Observed behaviour, not a clinical rule.

-- 1. Moments of the fitted period: mean and standard deviation of each variable and every correlation, per
--    horizon. Input of forecast_personal_fit.py.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT (active_params::jsonb ->> 'dia_hours')::float / 5.0 sc
        FROM ml_training_data_v2 WHERE active_params IS NOT NULL ORDER BY feature_time DESC LIMIT 1),
act AS (
  SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / lim.sc) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
             WHERE (m / lim.sc) >= p0.t AND (m / lim.sc) < p1.t) a
  FROM lim, generate_series(0, floor(300 * lim.sc)::int - 1) m),
cdf AS MATERIALIZED (
  SELECT array_agg(c ORDER BY m) arr, count(*)::int dia
  FROM (SELECT m, coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER () c
        FROM act) q),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
ev AS MATERIALIZED (
  SELECT extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60.0 tm, coalesce(insulin, 0) u, coalesce(carbs, 0) cg
  FROM treatments WHERE insulin > 0 OR carbs > 0),
a AS MATERIALIZED (
  SELECT g.b, g.v bg0, g.v - g3.v d15, g.v - g6.v d30
  FROM g JOIN g g3 ON g3.b = g.b - 3 JOIN g g6 ON g6.b = g.b - 6
  WHERE g.b < floor(extract(epoch FROM timestamptz :split) / 300)),
k AS (
  SELECT a.b, o.o, min(a.b * 5 - ev.tm) le,
         coalesce(sum(ev.u * (CASE WHEN a.b * 5 - ev.tm + o.o >= cdf.dia THEN 1 WHEN a.b * 5 - ev.tm + o.o < 0 THEN 0
                                   ELSE cdf.arr[floor(a.b * 5 - ev.tm + o.o)::int + 1] END)), 0) fi,
         coalesce(sum(ev.cg * greatest(0, least(1, (a.b * 5 - ev.tm + o.o) / 240.0))), 0) fc
  FROM a CROSS JOIN cdf LEFT JOIN ev ON ev.tm <= a.b * 5 AND ev.tm > a.b * 5 - 480
         CROSS JOIN (VALUES (-30), (0), (30), (60), (120)) o(o)
  GROUP BY a.b, o.o),
w AS MATERIALIZED (
  SELECT b, min(le) le,
         max(fi) FILTER (WHERE o = -30) im, max(fi) FILTER (WHERE o = 0) i0, max(fi) FILTER (WHERE o = 30) i30,
         max(fi) FILTER (WHERE o = 60) i60, max(fi) FILTER (WHERE o = 120) i120,
         max(fc) FILTER (WHERE o = -30) cm, max(fc) FILTER (WHERE o = 0) c0, max(fc) FILTER (WHERE o = 30) c30,
         max(fc) FILTER (WHERE o = 60) c60, max(fc) FILTER (WHERE o = 120) c120
  FROM k GROUP BY b),
r AS MATERIALIZED (
  SELECT hh.h,
         ARRAY[a.bg0 - 120, a.d15, a.d30,
               (CASE hh.h WHEN 30 THEN w.i30 WHEN 60 THEN w.i60 ELSE w.i120 END) - w.i0,
               (CASE hh.h WHEN 30 THEN w.c30 WHEN 60 THEN w.c60 ELSE w.c120 END) - w.c0,
               w.i0 - w.im, w.c0 - w.cm, sin(2 * pi() * z.hr / 24), cos(2 * pi() * z.hr / 24), t.v - a.bg0]::float[] x
  FROM a JOIN w USING (b) CROSS JOIN (VALUES (30), (60), (120)) hh(h) JOIN g t ON t.b = a.b + hh.h / 5
         CROSS JOIN LATERAL (
           SELECT extract(epoch FROM (to_timestamp(a.b * 300) AT TIME ZONE 'Europe/Madrid')::time) / 3600.0 hr) z)
SELECT h, i, j, count(*),
       CASE WHEN i = j THEN round(avg(x[i])::numeric, 5) END, CASE WHEN i = j THEN round(stddev_pop(x[i])::numeric, 5) END,
       round(corr(x[i], x[j])::numeric, 6)
FROM r, generate_series(1, 10) i, generate_series(i, 10) j GROUP BY h, i, j ORDER BY 1, 2, 3;

-- 2. Every fitted model against what glucose did from :split on, next to "glucose stays as it is" on the same
--    points, per horizon and context (last logged event up to 15 min before, up to 3 h before, or none in 3 h).
--    Columns: model, horizon, context, points, mean absolute error of "stays" and of the model, root mean square
--    error of both, bias, lows announced (< 70 mg/dL), announced that did not happen, lows that happened, lows not
--    announced, percentiles 10 and 90 of (real - model) and of the real change.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT (active_params::jsonb ->> 'dia_hours')::float / 5.0 sc
        FROM ml_training_data_v2 WHERE active_params IS NOT NULL ORDER BY feature_time DESC LIMIT 1),
act AS (
  SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / lim.sc) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
             WHERE (m / lim.sc) >= p0.t AND (m / lim.sc) < p1.t) a
  FROM lim, generate_series(0, floor(300 * lim.sc)::int - 1) m),
cdf AS MATERIALIZED (
  SELECT array_agg(c ORDER BY m) arr, count(*)::int dia
  FROM (SELECT m, coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER () c
        FROM act) q),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings
  WHERE validation_status = 'accepted' AND measured_at >= timestamptz :split - interval '1 day' GROUP BY 1),
ev AS MATERIALIZED (
  SELECT extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60.0 tm, coalesce(insulin, 0) u, coalesce(carbs, 0) cg
  FROM treatments
  WHERE (insulin > 0 OR carbs > 0) AND created_at AT TIME ZONE 'UTC' >= timestamptz :split - interval '2 days'),
a AS MATERIALIZED (
  SELECT g.b, g.v bg0, g.v - g3.v d15, g.v - g6.v d30
  FROM g JOIN g g3 ON g3.b = g.b - 3 JOIN g g6 ON g6.b = g.b - 6
  WHERE g.b >= floor(extract(epoch FROM timestamptz :split) / 300)),
k AS (
  SELECT a.b, o.o, min(a.b * 5 - ev.tm) le,
         coalesce(sum(ev.u * (CASE WHEN a.b * 5 - ev.tm + o.o >= cdf.dia THEN 1 WHEN a.b * 5 - ev.tm + o.o < 0 THEN 0
                                   ELSE cdf.arr[floor(a.b * 5 - ev.tm + o.o)::int + 1] END)), 0) fi,
         coalesce(sum(ev.cg * greatest(0, least(1, (a.b * 5 - ev.tm + o.o) / 240.0))), 0) fc
  FROM a CROSS JOIN cdf LEFT JOIN ev ON ev.tm <= a.b * 5 AND ev.tm > a.b * 5 - 480
         CROSS JOIN (VALUES (-30), (0), (30), (60), (120)) o(o)
  GROUP BY a.b, o.o),
w AS MATERIALIZED (
  SELECT b, min(le) le,
         max(fi) FILTER (WHERE o = -30) im, max(fi) FILTER (WHERE o = 0) i0, max(fi) FILTER (WHERE o = 30) i30,
         max(fi) FILTER (WHERE o = 60) i60, max(fi) FILTER (WHERE o = 120) i120,
         max(fc) FILTER (WHERE o = -30) cm, max(fc) FILTER (WHERE o = 0) c0, max(fc) FILTER (WHERE o = 30) c30,
         max(fc) FILTER (WHERE o = 60) c60, max(fc) FILTER (WHERE o = 120) c120
  FROM k GROUP BY b),
r AS MATERIALIZED (
  SELECT hh.h, CASE WHEN w.le <= 15 THEN '1just' WHEN w.le <= 180 THEN '2ev3h' ELSE '3quiet' END ctx,
         ARRAY[a.bg0 - 120, a.d15, a.d30,
               (CASE hh.h WHEN 30 THEN w.i30 WHEN 60 THEN w.i60 ELSE w.i120 END) - w.i0,
               (CASE hh.h WHEN 30 THEN w.c30 WHEN 60 THEN w.c60 ELSE w.c120 END) - w.c0,
               w.i0 - w.im, w.c0 - w.cm, sin(2 * pi() * z.hr / 24), cos(2 * pi() * z.hr / 24), t.v - a.bg0]::float[] x
  FROM a JOIN w USING (b) CROSS JOIN (VALUES (30), (60), (120)) hh(h) JOIN g t ON t.b = a.b + hh.h / 5
         CROSS JOIN LATERAL (
           SELECT extract(epoch FROM (to_timestamp(a.b * 300) AT TIME ZONE 'Europe/Madrid')::time) / 3600.0 hr) z),
q AS (
  SELECT m.model, r.h, r.ctx, r.x[1] + 120 bg0, r.x[10] y,
         m.c[1] + (SELECT sum(m.c[i + 1] * r.x[i]) FROM generate_series(1, 9) i) p
  FROM r JOIN (VALUES :models) m(model, h, c) ON m.h = r.h)
SELECT model, h, coalesce(ctx, 'ALL'), count(*),
       round(avg(abs(y))::numeric, 1), round(avg(abs(y - p))::numeric, 1),
       round(sqrt(avg(y * y))::numeric, 1), round(sqrt(avg((y - p) * (y - p)))::numeric, 1), round(avg(p - y)::numeric, 1),
       sum((bg0 + p < 70)::int), sum((bg0 + p < 70 AND bg0 + y >= 70)::int),
       sum((bg0 + y < 70)::int), sum((bg0 + y < 70 AND bg0 + p >= 70)::int),
       round(percentile_cont(0.1) WITHIN GROUP (ORDER BY y - p)), round(percentile_cont(0.9) WITHIN GROUP (ORDER BY y - p)),
       round(percentile_cont(0.1) WITHIN GROUP (ORDER BY y)), round(percentile_cont(0.9) WITHIN GROUP (ORDER BY y))
FROM q GROUP BY model, h, ROLLUP(ctx) ORDER BY 2, 3, 1;

-- 3. The formula with the settings Legacy stored at each moment (glucose - sensitivity x insulin acting +
--    sensitivity / ratio x carbs absorbed), alone and with a correction by what was observed: the difference
--    between the real change of the last 30 min and the one the formula gives for them, carried forward with a
--    speed that fades linearly over 60 min (the idea of Loop's retrospective correction, simplified; not a port).
--    Only the points that have stored settings. Columns: horizon, context, points, mean absolute error of
--    "stays", the formula, the corrected formula, the correction alone, model B and model E; bias of the formula
--    and of the corrected one; lows each announced that did not happen; lows that happened; and those each
--    announced.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT (active_params::jsonb ->> 'dia_hours')::float / 5.0 sc
        FROM ml_training_data_v2 WHERE active_params IS NOT NULL ORDER BY feature_time DESC LIMIT 1),
act AS (
  SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / lim.sc) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
             WHERE (m / lim.sc) >= p0.t AND (m / lim.sc) < p1.t) a
  FROM lim, generate_series(0, floor(300 * lim.sc)::int - 1) m),
cdf AS MATERIALIZED (
  SELECT array_agg(c ORDER BY m) arr, count(*)::int dia
  FROM (SELECT m, coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER () c
        FROM act) q),
f AS MATERIALIZED (
  SELECT floor(extract(epoch FROM feature_time AT TIME ZONE 'UTC') / 300)::bigint b,
         avg((active_params::jsonb ->> 'isf')::float) isf, avg((active_params::jsonb ->> 'icr')::float) icr
  FROM ml_training_data_v2 WHERE active_params IS NOT NULL GROUP BY 1),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings
  WHERE validation_status = 'accepted' AND measured_at >= timestamptz :split - interval '1 day' GROUP BY 1),
ev AS MATERIALIZED (
  SELECT extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60.0 tm, coalesce(insulin, 0) u, coalesce(carbs, 0) cg
  FROM treatments
  WHERE (insulin > 0 OR carbs > 0) AND created_at AT TIME ZONE 'UTC' >= timestamptz :split - interval '2 days'),
a AS MATERIALIZED (
  SELECT g.b, g.v bg0, g.v - g3.v d15, g.v - g6.v d30, f.isf, f.icr
  FROM g JOIN g g3 ON g3.b = g.b - 3 JOIN g g6 ON g6.b = g.b - 6 JOIN f ON f.b = g.b
  WHERE f.isf > 0 AND f.icr > 0 AND g.b >= floor(extract(epoch FROM timestamptz :split) / 300)),
k AS (
  SELECT a.b, o.o, min(a.b * 5 - ev.tm) le,
         coalesce(sum(ev.u * (CASE WHEN a.b * 5 - ev.tm + o.o >= cdf.dia THEN 1 WHEN a.b * 5 - ev.tm + o.o < 0 THEN 0
                                   ELSE cdf.arr[floor(a.b * 5 - ev.tm + o.o)::int + 1] END)), 0) fi,
         coalesce(sum(ev.cg * greatest(0, least(1, (a.b * 5 - ev.tm + o.o) / 240.0))), 0) fc
  FROM a CROSS JOIN cdf LEFT JOIN ev ON ev.tm <= a.b * 5 AND ev.tm > a.b * 5 - 480
         CROSS JOIN (VALUES (-30), (0), (30), (60), (120)) o(o)
  GROUP BY a.b, o.o),
w AS MATERIALIZED (
  SELECT b, min(le) le,
         max(fi) FILTER (WHERE o = -30) im, max(fi) FILTER (WHERE o = 0) i0, max(fi) FILTER (WHERE o = 30) i30,
         max(fi) FILTER (WHERE o = 60) i60, max(fi) FILTER (WHERE o = 120) i120,
         max(fc) FILTER (WHERE o = -30) cm, max(fc) FILTER (WHERE o = 0) c0, max(fc) FILTER (WHERE o = 30) c30,
         max(fc) FILTER (WHERE o = 60) c60, max(fc) FILTER (WHERE o = 120) c120
  FROM k GROUP BY b),
r AS MATERIALIZED (
  SELECT hh.h, CASE WHEN w.le <= 15 THEN '1just' WHEN w.le <= 180 THEN '2ev3h' ELSE '3quiet' END ctx,
         a.bg0, t.v - a.bg0 y, -a.isf * z.ih + a.isf / a.icr * z.ch lin,
         (a.d30 - (-a.isf * (w.i0 - w.im) + a.isf / a.icr * (w.c0 - w.cm)))
           * (CASE WHEN hh.h >= 60 THEN 1 ELSE hh.h / 30.0 - hh.h * hh.h / 3600.0 END) rc,
         ARRAY[a.bg0 - 120, a.d15, a.d30, z.ih, z.ch, w.i0 - w.im, w.c0 - w.cm]::float[] x
  FROM a JOIN w USING (b) CROSS JOIN (VALUES (30), (60), (120)) hh(h) JOIN g t ON t.b = a.b + hh.h / 5
         CROSS JOIN LATERAL (
           SELECT (CASE hh.h WHEN 30 THEN w.i30 WHEN 60 THEN w.i60 ELSE w.i120 END) - w.i0 ih,
                  (CASE hh.h WHEN 30 THEN w.c30 WHEN 60 THEN w.c60 ELSE w.c120 END) - w.c0 ch) z),
q AS (
  SELECT r.*, m.cb[1] + (SELECT sum(m.cb[i + 1] * r.x[i]) FROM generate_series(1, 3) i) pb,
         m.ce[1] + (SELECT sum(m.ce[i + 1] * r.x[i]) FROM generate_series(1, 7) i) pe
  FROM r JOIN (VALUES :pair) m(h, cb, ce) ON m.h = r.h)
SELECT h, coalesce(ctx, 'ALL'), count(*),
       round(avg(abs(y))::numeric, 1), round(avg(abs(y - lin))::numeric, 1), round(avg(abs(y - lin - rc))::numeric, 1),
       round(avg(abs(y - rc))::numeric, 1), round(avg(abs(y - pb))::numeric, 1), round(avg(abs(y - pe))::numeric, 1),
       round(avg(lin - y)::numeric, 1), round(avg(lin + rc - y)::numeric, 1),
       sum((bg0 + lin < 70 AND bg0 + y >= 70)::int), sum((bg0 + lin + rc < 70 AND bg0 + y >= 70)::int),
       sum((bg0 + y < 70)::int), sum((bg0 + y < 70 AND bg0 + lin + rc < 70)::int), sum((bg0 + y < 70 AND bg0 + lin < 70)::int)
FROM q GROUP BY h, ROLLUP(ctx) ORDER BY 1, 2;
