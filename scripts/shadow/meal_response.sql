-- What glucose did four hours after each isolated meal of the owner's real history, and whether a formula that
-- counts the dose explains it (LF-015, measurement of 2026-12-07).
--
-- Read-only: SELECT statements only, meant to run inside the Legacy database container with
--   PGOPTIONS='-c default_transaction_read_only=on -c statement_timeout=120000'
--   psql -X -A -t -P pager=off -v split="'2026-11-06'" -v split_utc="'2026-11-06 00:00+00'" -v line="<rows>" \
--        -f meal_response.sql </dev/null
-- Always without a terminal and with the pager off, or psql waits for a pager and hangs.
-- Needs the owner's explicit authorisation each time. Everything is computed inside the database and only the
-- aggregate rows below leave it: no reading, treatment, note or setting is exported. Ratio, sensitivity and target
-- are used inside the database and never printed; the ratio only leaves as a quotient against itself. Never commit
-- an output of this file.
--
-- This file is the consolidated, parameterised form of the queries. The run of 2026-12-07 used equivalent
-- statements passed inline (through an environment variable and `psql -c`) with the split fixed; this exact file
-- has not been executed yet, so check its first run against the published aggregates.
--
--   :split   instant (UTC, no zone, like treatments.created_at) that separates the fitted period from the measured one
--
-- A meal: a treatment with insulin and carbs whose calculation trace stores the ratio, sensitivity, target and
-- IOB Legacy used for it. Isolated: no other insulin or carbs in the four hours after it and no other carbs in the
-- four hours before (earlier insulin is the stored IOB). Glucose at the meal and four hours later is the accepted
-- reading of that five-minute slot; a meal without either is left out, never filled in.
--   d   real change of glucose at four hours
--   uc  insulin that would have left glucose where it was: dose + IOB + d / sensitivity
--   x1  carbs / ratio (the insulin the settings give the carbs)      x2  (fat + protein) / ratio
-- Approximation: at four hours the insulin and the carbs are taken as fully acted and absorbed.
-- Results: docs/audit/legacy-meal-response-2026-12-07-e48c4ab8.md. Observed behaviour, not a clinical rule.

-- 1. Per period (A before :split, B from it on) and slot of the local day (Europe/Madrid: 05-11, 11-17, rest):
--    meals; median of the change, of the dose over x1 and of (fat + protein) / carbs; observed ratio over the
--    configured one (sum of x1 over sum of uc) with the percentiles 25 and 75 of the same quotient per meal; mean
--    absolute error at four hours of "glucose stays as it is", of the formula with the settings, and of the formula
--    with the slot's observed ratio fitted in A; bias of both formulas; lows (< 70 mg/dL) each announced that did
--    not happen; lows that happened.
WITH m AS (
  SELECT id, created_at t0, extract(epoch FROM created_at AT TIME ZONE 'UTC') ep, insulin u, carbs c,
         coalesce(fat, 0) + coalesce(protein, 0) fp,
         (calculation_trace::jsonb #>> '{applied_ratios,cr_g_per_u}')::float cr,
         (calculation_trace::jsonb #>> '{applied_ratios,effective_isf_mgdl_per_u}')::float isf,
         (calculation_trace::jsonb #>> '{context,iob}')::float iob
  FROM treatments
  WHERE created_at >= '2026-08-09' AND insulin > 0 AND carbs > 0
    AND jsonb_typeof(calculation_trace::jsonb) = 'object' AND calculation_trace::jsonb ? 'applied_ratios'),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
x AS (
  SELECT CASE WHEN m.t0 < :split THEN 'A' ELSE 'B' END per,
         CASE WHEN h.hr >= 5 AND h.hr < 11 THEN '1desayuno' WHEN h.hr >= 11 AND h.hr < 17 THEN '2comida' ELSE '3cena' END slot,
         m.*, g0.v bg0, g1.v - g0.v d, m.u + m.iob + (g1.v - g0.v) / m.isf uc
  FROM m CROSS JOIN LATERAL (SELECT extract(hour FROM (m.t0 AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr) h
         JOIN g g0 ON g0.b = floor(m.ep / 300)::bigint JOIN g g1 ON g1.b = floor((m.ep + 14400) / 300)::bigint
  WHERE m.cr > 0 AND m.isf > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m.id AND (o.insulin > 0 OR o.carbs > 0)
                      AND o.created_at > m.t0 AND o.created_at <= m.t0 + interval '240 min')
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m.id AND o.carbs > 0
                      AND o.created_at <= m.t0 AND o.created_at > m.t0 - interval '240 min')),
fit AS (SELECT slot, sum(c / cr) / sum(uc) rel FROM x WHERE per = 'A' GROUP BY slot),
y AS (
  SELECT x.*, x.isf * (x.c / x.cr - x.u - x.iob) pc, x.isf * ((x.c / x.cr) / fit.rel - x.u - x.iob) pf
  FROM x JOIN fit USING (slot))
SELECT per, coalesce(slot, 'ALL'), count(*),
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY d)),
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY u / (c / cr)))::numeric, 2),
       round((percentile_cont(0.5) WITHIN GROUP (ORDER BY fp / c))::numeric, 2),
       round((sum(c / cr) / sum(uc))::numeric, 2),
       round((percentile_cont(0.25) WITHIN GROUP (ORDER BY (c / cr) / uc) FILTER (WHERE uc > 0))::numeric, 2),
       round((percentile_cont(0.75) WITHIN GROUP (ORDER BY (c / cr) / uc) FILTER (WHERE uc > 0))::numeric, 2),
       round(avg(abs(d))::numeric, 1), round(avg(abs(d - pc))::numeric, 1), round(avg(abs(d - pf))::numeric, 1),
       round(avg(pc - d)::numeric, 1), round(avg(pf - d)::numeric, 1),
       sum((bg0 + pc < 70 AND bg0 + d >= 70)::int), sum((bg0 + pf < 70 AND bg0 + d >= 70)::int), sum((bg0 + d < 70)::int)
FROM y GROUP BY per, ROLLUP(slot) ORDER BY 1, 2;

-- 2. The same meals with fat and protein counted. Per slot, least squares without intercept on period A of
--    uc = a * x1 + b * x2 (a: share of the configured carb insulin the carbs needed; b: grams of carbs one gram of
--    fat plus protein counted as). Then, per period and slot: meals, a, b, mean absolute error at four hours of
--    "stays", of that formula, of the slot's mean change in A, of "glucose returns to the target" and of a line on
--    the level over the target fitted in A; bias of the formula; lows it announced that did not happen; and the
--    correlation of what the level line leaves unexplained with the dose beyond x1, with x1 and with x2.
WITH m AS (
  SELECT id, created_at t0, extract(epoch FROM created_at AT TIME ZONE 'UTC') ep, insulin u, carbs c,
         coalesce(fat, 0) + coalesce(protein, 0) fp,
         (calculation_trace::jsonb #>> '{applied_ratios,cr_g_per_u}')::float cr,
         (calculation_trace::jsonb #>> '{applied_ratios,effective_isf_mgdl_per_u}')::float isf,
         (calculation_trace::jsonb #>> '{applied_ratios,target_mgdl}')::float tg,
         (calculation_trace::jsonb #>> '{context,iob}')::float iob
  FROM treatments
  WHERE created_at >= '2026-08-09' AND insulin > 0 AND carbs > 0
    AND jsonb_typeof(calculation_trace::jsonb) = 'object' AND calculation_trace::jsonb ? 'applied_ratios'),
g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
x AS (
  SELECT CASE WHEN m.t0 < :split THEN 'A' ELSE 'B' END per,
         CASE WHEN h.hr >= 5 AND h.hr < 11 THEN '1desayuno' WHEN h.hr >= 11 AND h.hr < 17 THEN '2comida' ELSE '3cena' END slot,
         m.*, g0.v bg0, g1.v - g0.v d, m.u + m.iob + (g1.v - g0.v) / m.isf uc, m.c / m.cr x1, m.fp / m.cr x2
  FROM m CROSS JOIN LATERAL (SELECT extract(hour FROM (m.t0 AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr) h
         JOIN g g0 ON g0.b = floor(m.ep / 300)::bigint JOIN g g1 ON g1.b = floor((m.ep + 14400) / 300)::bigint
  WHERE m.cr > 0 AND m.isf > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m.id AND (o.insulin > 0 OR o.carbs > 0)
                      AND o.created_at > m.t0 AND o.created_at <= m.t0 + interval '240 min')
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m.id AND o.carbs > 0
                      AND o.created_at <= m.t0 AND o.created_at > m.t0 - interval '240 min')),
s AS (
  SELECT slot, sum(x1 * x1) s11, sum(x1 * x2) s12, sum(x2 * x2) s22, sum(x1 * uc) s1y, sum(x2 * uc) s2y, avg(d) md,
         regr_slope(d, bg0 - tg) rs, regr_intercept(d, bg0 - tg) ri
  FROM x WHERE per = 'A' GROUP BY slot),
fit AS (
  SELECT slot, (s1y * s22 - s2y * s12) / (s11 * s22 - s12 * s12) a, (s2y * s11 - s1y * s12) / (s11 * s22 - s12 * s12) b,
         md, rs, ri
  FROM s),
y AS (
  SELECT x.*, fit.a, fit.b, x.isf * (fit.a * x.x1 + fit.b * x.x2 - x.u - x.iob) p2, fit.md pm, x.tg - x.bg0 pt,
         fit.ri + fit.rs * (x.bg0 - x.tg) pr
  FROM x JOIN fit USING (slot))
SELECT per, coalesce(slot, 'ALL'), count(*),
       CASE WHEN slot IS NOT NULL THEN round(max(a)::numeric, 2) END, CASE WHEN slot IS NOT NULL THEN round(max(b)::numeric, 3) END,
       round(avg(abs(d))::numeric, 1), round(avg(abs(d - p2))::numeric, 1), round(avg(abs(d - pm))::numeric, 1),
       round(avg(abs(d - pt))::numeric, 1), round(avg(abs(d - pr))::numeric, 1), round(avg(p2 - d)::numeric, 1),
       sum((bg0 + p2 < 70 AND bg0 + d >= 70)::int),
       round(corr(d - pr, u - x1)::numeric, 2), round(corr(d - pr, x1)::numeric, 2), round(corr(d - pr, x2)::numeric, 2)
FROM y GROUP BY per, ROLLUP(slot) ORDER BY 1, 2;

-- 3. The typical path after a meal against the trend line Next draws (measurement of the same day, second run).
--    Anchors: the time of every logged meal (carbs > 0) and 30 and 60 min later while no other meal is logged in
--    between; no isolation here. Slot as above. :line holds the rows `(<h>,ARRAY[intercept,c1,c2,c3])` of the
--    line (glucose - 120, change of the last 15 and of the last 30 min) fitted on every five-minute point before
--    :split; they are personal and never committed. Per minutes since the meal, horizon and slot, on period B:
--    meals; meals of A; mean change of A; mean of (real - line) in A; mean absolute error of "stays", the line,
--    the slot's mean change, a line on the level fitted per group in A, and the line plus the slot's mean
--    departure; bias of the line and of the last one; standard deviation of the real change, of the line and of
--    the last one; lows the last one announced that did not happen; lows that happened.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS (
  SELECT id, created_at t0, extract(epoch FROM created_at AT TIME ZONE 'UTC') ep,
         extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr
  FROM treatments WHERE created_at >= '2026-08-09' AND carbs > 0),
x AS (
  SELECT CASE WHEN m.t0 + kk.k * interval '1 min' < :split THEN 'A' ELSE 'B' END per,
         CASE WHEN m.hr >= 5 AND m.hr < 11 THEN '1desayuno' WHEN m.hr >= 11 AND m.hr < 17 THEN '2comida' ELSE '3cena' END slot,
         kk.k, c.h, a.v bg0, t.v - a.v y,
         c.c[1] + c.c[2] * (a.v - 120) + c.c[3] * (a.v - a3.v) + c.c[4] * (a.v - a6.v) pb
  FROM m CROSS JOIN (VALUES (0), (30), (60)) kk(k) CROSS JOIN (VALUES :line) c(h, c)
         JOIN g a ON a.b = floor((m.ep + kk.k * 60) / 300)::bigint JOIN g a3 ON a3.b = a.b - 3
         JOIN g a6 ON a6.b = a.b - 6 JOIN g t ON t.b = a.b + c.h / 5
  WHERE NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m.id AND o.carbs > 0
                      AND o.created_at > m.t0 AND o.created_at <= m.t0 + kk.k * interval '1 min')),
f AS (
  SELECT slot, k, h, count(*) na, avg(y) md, avg(y - pb) mr, regr_slope(y, bg0) rs, regr_intercept(y, bg0) ri
  FROM x WHERE per = 'A' GROUP BY slot, k, h)
SELECT k, h, coalesce(slot, 'ALL'), count(*), CASE WHEN slot IS NOT NULL THEN max(na) END,
       CASE WHEN slot IS NOT NULL THEN round(max(md)::numeric, 1) END, CASE WHEN slot IS NOT NULL THEN round(max(mr)::numeric, 1) END,
       round(avg(abs(y))::numeric, 1), round(avg(abs(y - pb))::numeric, 1), round(avg(abs(y - md))::numeric, 1),
       round(avg(abs(y - ri - rs * bg0))::numeric, 1), round(avg(abs(y - pb - mr))::numeric, 1),
       round(avg(pb - y)::numeric, 1), round(avg(pb + mr - y)::numeric, 1),
       round(stddev_pop(y)::numeric, 1), round(stddev_pop(pb)::numeric, 1), round(stddev_pop(pb + mr)::numeric, 1),
       sum((bg0 + pb + mr < 70 AND bg0 + y >= 70)::int), sum((bg0 + y < 70)::int)
FROM x JOIN f USING (slot, k, h) WHERE per = 'B' GROUP BY k, h, ROLLUP(slot) ORDER BY 1, 2, 3;

-- 4. The design as Next applies it (ADR 0093): every five-minute reading with a logged meal in the three hours
--    before, grouped by the slot of that meal and by 30-minute stretches since it (k = 0..5). The path of a group
--    is, on period A, the mean change minus what the line (:line, as in statement 3) states for the mean reading of
--    the group. Per stretch, horizon and slot on period B, and their roll-ups: meals, readings, meals of A, the
--    path, mean absolute error of "stays", the line and the line plus the path, and the bias of the last two.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS MATERIALIZED (
  SELECT id, floor(extract(epoch FROM created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr
  FROM treatments WHERE created_at >= '2026-08-09' AND carbs > 0),
an AS MATERIALIZED (
  SELECT a.b, a.v, a.v - a3.v d15, a.v - a6.v d30, l.id,
         CASE WHEN l.hr >= 5 AND l.hr < 11 THEN 'breakfast' WHEN l.hr >= 11 AND l.hr < 17 THEN 'lunch' ELSE 'dinner' END slot,
         ((a.b - l.mb) / 6)::int k
  FROM g a JOIN g a3 ON a3.b = a.b - 3 JOIN g a6 ON a6.b = a.b - 6
       CROSS JOIN LATERAL (SELECT id, mb, hr FROM m WHERE m.mb <= a.b AND m.mb > a.b - 36 ORDER BY m.mb DESC LIMIT 1) l),
x AS (
  SELECT CASE WHEN an.b < floor(extract(epoch FROM timestamptz :split_utc) / 300) THEN 'A' ELSE 'B' END per,
         an.slot, an.k, c.h, an.id, an.v, an.d15, an.d30, t.v - an.v y, c.c
  FROM an CROSS JOIN (VALUES :line) c(h, c) JOIN g t ON t.b = an.b + c.h / 5),
f AS (
  SELECT slot, k, h, count(DISTINCT id) ma,
         avg(y) - (max(c[1]) + max(c[2]) * (avg(v) - 120) + max(c[3]) * avg(d15) + max(c[4]) * avg(d30)) mr
  FROM x WHERE per = 'A' GROUP BY slot, k, h),
y AS (
  SELECT x.*, f.mr, f.ma, x.c[1] + x.c[2] * (x.v - 120) + x.c[3] * x.d15 + x.c[4] * x.d30 pb
  FROM x JOIN f USING (slot, k, h) WHERE x.per = 'B')
SELECT k, h, coalesce(slot, 'ALL'), count(DISTINCT id), count(*), CASE WHEN slot IS NOT NULL THEN max(ma) END,
       CASE WHEN slot IS NOT NULL THEN round(max(mr)::numeric, 1) END,
       round(avg(abs(y))::numeric, 1), round(avg(abs(y - pb))::numeric, 1), round(avg(abs(y - pb - mr))::numeric, 1),
       round(avg(pb - y)::numeric, 1), round(avg(pb + mr - y)::numeric, 1)
FROM y GROUP BY GROUPING SETS ((k, h, slot), (k, h), (h), ()) ORDER BY 1, 2, 3;

-- 5. The seed of those paths: per slot, stretch (in minutes) and horizon over the whole period, meals, readings and
--    the sums of the change, of the level and of the change of the last 15 and 30 min, as the `path` lines of the
--    seed file of ADR 0093, plus its `period` line. Aggregates only; the output is personal and is never committed.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS MATERIALIZED (
  SELECT id, floor(extract(epoch FROM created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr
  FROM treatments WHERE created_at >= '2026-08-09' AND carbs > 0),
an AS MATERIALIZED (
  SELECT a.b, a.v, a.v - a3.v d15, a.v - a6.v d30, l.id,
         CASE WHEN l.hr >= 5 AND l.hr < 11 THEN 'breakfast' WHEN l.hr >= 11 AND l.hr < 17 THEN 'lunch' ELSE 'dinner' END slot,
         ((a.b - l.mb) / 6)::int k
  FROM g a JOIN g a3 ON a3.b = a.b - 3 JOIN g a6 ON a6.b = a.b - 6
       CROSS JOIN LATERAL (SELECT id, mb, hr FROM m WHERE m.mb <= a.b AND m.mb > a.b - 36 ORDER BY m.mb DESC LIMIT 1) l),
x AS (
  SELECT an.*, hh.h, t.v - an.v y
  FROM an CROSS JOIN (VALUES (30), (60), (90), (120)) hh(h) JOIN g t ON t.b = an.b + hh.h / 5)
SELECT 'path ' || slot || ' ' || (k * 30) || ' ' || h || ' ' || count(DISTINCT id) || ' ' || count(*) || ' ' ||
       round(sum(y)) || ' ' || round(sum(v)) || ' ' || round(sum(d15)) || ' ' || round(sum(d30))
FROM x GROUP BY slot, k, h
UNION ALL SELECT 'period ' || min(b) * 300000 || ' ' || max(b) * 300000 FROM an ORDER BY 1;

-- 6. Does the rise depend on the carbs of that meal? Meals with no other meal logged in the two hours before or the
--    three after, a reading at the meal, one and two hours later and at least 30 readings in those three hours.
--    Per carb bin, per slot and bin, and correlations (x100) per slot: meals and medians of carbs, fat + protein,
--    change at 1 h and 2 h, highest rise in three hours with its percentiles 10 and 90, and minutes to the peak.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS (
  SELECT t.id, floor(extract(epoch FROM t.created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (t.created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr, t.carbs c,
         coalesce(t.fat, 0) + coalesce(t.protein, 0) fp, coalesce(t.insulin, 0) u
  FROM treatments t
  WHERE t.created_at >= '2026-08-09' AND t.carbs > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> t.id AND o.carbs > 0
                      AND o.created_at > t.created_at - interval '120 min' AND o.created_at <= t.created_at + interval '180 min')),
x AS (
  SELECT m.*, CASE WHEN m.hr >= 5 AND m.hr < 11 THEN '1des' WHEN m.hr >= 11 AND m.hr < 17 THEN '2com' ELSE '3cen' END slot,
         CASE WHEN m.c < 10 THEN 'a<10' WHEN m.c < 20 THEN 'b10-20' WHEN m.c < 40 THEN 'c20-40' WHEN m.c < 60 THEN 'd40-60' ELSE 'e60+' END bin,
         g0.v bg0, g1.v - g0.v y60, g2.v - g0.v y120, p.mx - g0.v peak, p.tp
  FROM m JOIN g g0 ON g0.b = m.mb JOIN g g1 ON g1.b = m.mb + 12 JOIN g g2 ON g2.b = m.mb + 24
       CROSS JOIN LATERAL (SELECT max(q.v) mx, (array_agg(q.b ORDER BY q.v DESC))[1] - m.mb tp, count(*) n
                           FROM g q WHERE q.b > m.mb AND q.b <= m.mb + 36) p
  WHERE p.n >= 30)
SELECT 'bin', bin, count(*), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY c)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY fp)),
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY y60)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY y120)),
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY peak)), round(percentile_cont(0.1) WITHIN GROUP (ORDER BY peak)),
       round(percentile_cont(0.9) WITHIN GROUP (ORDER BY peak)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY tp * 5))
FROM x GROUP BY bin
UNION ALL
SELECT 'slotbin', slot || ' ' || bin, count(*), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY c)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY fp)),
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY y60)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY y120)),
       round(percentile_cont(0.5) WITHIN GROUP (ORDER BY peak)), round(percentile_cont(0.1) WITHIN GROUP (ORDER BY peak)),
       round(percentile_cont(0.9) WITHIN GROUP (ORDER BY peak)), round(percentile_cont(0.5) WITHIN GROUP (ORDER BY tp * 5))
FROM x GROUP BY slot, bin
UNION ALL
SELECT 'corr', coalesce(slot, 'ALL'), count(*), round((100 * corr(y60, c))::numeric), round((100 * corr(y120, c))::numeric),
       round((100 * corr(peak, c))::numeric), round((100 * corr(peak, fp))::numeric), round((100 * corr(peak, u))::numeric),
       round((100 * corr(peak, bg0))::numeric), round((100 * corr(y60, fp))::numeric), round((100 * corr(c, u))::numeric)
FROM x GROUP BY ROLLUP(slot) ORDER BY 1, 2;

-- 7. Whether those carbs predict on period B. Base, per slot and fitted on A: a line on the glucose of the meal.
--    Added: a slope on the carbs above or below the slot's mean, on what the base leaves unexplained, pooled over
--    the slots or per slot. Per target (change at 1 h, at 2 h, highest rise) and slot on B: meals, meals of 40 g
--    or more, both slopes per 10 g, mean absolute error of "stays", the base, base plus pooled slope, base plus
--    slot slope, and the last three on the meals of 40 g or more.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS (
  SELECT t.id, t.created_at t0, floor(extract(epoch FROM t.created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (t.created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr, t.carbs c
  FROM treatments t
  WHERE t.created_at >= '2026-08-09' AND t.carbs > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> t.id AND o.carbs > 0
                      AND o.created_at > t.created_at - interval '120 min' AND o.created_at <= t.created_at + interval '180 min')),
w AS (
  SELECT m.*, CASE WHEN m.t0 < :split THEN 'A' ELSE 'B' END per,
         CASE WHEN m.hr >= 5 AND m.hr < 11 THEN '1des' WHEN m.hr >= 11 AND m.hr < 17 THEN '2com' ELSE '3cen' END slot,
         g0.v bg0, g1.v - g0.v y60, g2.v - g0.v y120, p.mx - g0.v peak
  FROM m JOIN g g0 ON g0.b = m.mb JOIN g g1 ON g1.b = m.mb + 12 JOIN g g2 ON g2.b = m.mb + 24
       CROSS JOIN LATERAL (SELECT max(q.v) mx, count(*) n FROM g q WHERE q.b > m.mb AND q.b <= m.mb + 36) p
  WHERE p.n >= 30),
x AS (
  SELECT w.per, w.slot, w.c, w.bg0, o.what, o.y
  FROM w CROSS JOIN LATERAL (VALUES ('1h', w.y60), ('2h', w.y120), ('peak', w.peak)) o(what, y)),
f1 AS (SELECT slot, what, regr_slope(y, bg0) rs, regr_intercept(y, bg0) ri, avg(c) mc FROM x WHERE per = 'A' GROUP BY slot, what),
r AS (SELECT x.*, f1.ri + f1.rs * x.bg0 p1, x.c - f1.mc dc FROM x JOIN f1 USING (slot, what)),
f2 AS (SELECT what, regr_slope(y - p1, dc) s FROM r WHERE per = 'A' GROUP BY what),
f3 AS (SELECT slot, what, regr_slope(y - p1, dc) s FROM r WHERE per = 'A' GROUP BY slot, what),
z AS (SELECT r.*, f2.s sp, f3.s ss FROM r JOIN f2 USING (what) JOIN f3 USING (slot, what) WHERE r.per = 'B')
SELECT what, coalesce(slot, 'ALL'), count(*), sum((c >= 40)::int), round((10 * max(sp))::numeric, 1),
       CASE WHEN slot IS NOT NULL THEN round((10 * max(ss))::numeric, 1) END,
       round(avg(abs(y))::numeric, 1), round(avg(abs(y - p1))::numeric, 1), round(avg(abs(y - p1 - sp * dc))::numeric, 1),
       round(avg(abs(y - p1 - coalesce(ss, 0) * dc))::numeric, 1),
       round((avg(abs(y - p1)) FILTER (WHERE c >= 40))::numeric, 1),
       round((avg(abs(y - p1 - sp * dc)) FILTER (WHERE c >= 40))::numeric, 1),
       round((avg(abs(y - p1 - coalesce(ss, 0) * dc)) FILTER (WHERE c >= 40))::numeric, 1)
FROM z GROUP BY what, ROLLUP(slot) ORDER BY 1, 2;

-- 8. The design with the carbs of the meal (ADR 0093). As statement 4, plus a slope on the carbs of the anchor's
--    last meal above or below the mean of its cell, fitted on A on what the line plus the path leaves unexplained,
--    per stretch and horizon over the slots (and, to compare, per horizon over stretches too). Per stretch and
--    horizon, per horizon and slot, and per horizon, on period B: meals, meals of 40 g or more, both slopes per
--    10 g, mean absolute error of "stays", the line, the line plus the path, plus the path and each slope; then the
--    line, the path and the path with the stretch slope on the meals of 40 g or more and on those under 20 g.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS MATERIALIZED (
  SELECT id, floor(extract(epoch FROM created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr, carbs c
  FROM treatments WHERE created_at >= '2026-08-09' AND carbs > 0),
an AS MATERIALIZED (
  SELECT a.b, a.v, a.v - a3.v d15, a.v - a6.v d30, l.id, l.c,
         CASE WHEN l.hr >= 5 AND l.hr < 11 THEN 'breakfast' WHEN l.hr >= 11 AND l.hr < 17 THEN 'lunch' ELSE 'dinner' END slot,
         ((a.b - l.mb) / 6)::int k
  FROM g a JOIN g a3 ON a3.b = a.b - 3 JOIN g a6 ON a6.b = a.b - 6
       CROSS JOIN LATERAL (SELECT id, mb, hr, c FROM m WHERE m.mb <= a.b AND m.mb > a.b - 36 ORDER BY m.mb DESC LIMIT 1) l),
x AS (
  SELECT CASE WHEN an.b < floor(extract(epoch FROM timestamptz :split_utc) / 300) THEN 'A' ELSE 'B' END per,
         an.slot, an.k, c.h, an.id, an.c, t.v - an.v y,
         t.v - an.v - (c.c[1] + c.c[2] * (an.v - 120) + c.c[3] * an.d15 + c.c[4] * an.d30) r
  FROM an CROSS JOIN (VALUES :line) c(h, c) JOIN g t ON t.b = an.b + c.h / 5),
f AS (SELECT slot, k, h, avg(r) mr, avg(c) mc FROM x WHERE per = 'A' GROUP BY slot, k, h),
bk AS (
  SELECT x.k, x.h, sum((x.c - f.mc) * (x.r - f.mr)) / sum((x.c - f.mc) * (x.c - f.mc)) beta
  FROM x JOIN f USING (slot, k, h) WHERE x.per = 'A' GROUP BY x.k, x.h),
bh AS (
  SELECT x.h, sum((x.c - f.mc) * (x.r - f.mr)) / sum((x.c - f.mc) * (x.c - f.mc)) beta
  FROM x JOIN f USING (slot, k, h) WHERE x.per = 'A' GROUP BY x.h),
y AS (
  SELECT x.*, f.mr, x.c - f.mc dc, bk.beta bkb, bh.beta bhb
  FROM x JOIN f USING (slot, k, h) JOIN bk USING (k, h) JOIN bh USING (h) WHERE x.per = 'B')
SELECT coalesce(k::text, 'ALL'), h, coalesce(slot, 'ALL'), count(DISTINCT id), count(DISTINCT id) FILTER (WHERE c >= 40),
       round((10 * max(bkb))::numeric, 1), round((10 * max(bhb))::numeric, 1),
       round(avg(abs(y))::numeric, 1), round(avg(abs(r))::numeric, 1), round(avg(abs(r - mr))::numeric, 1),
       round(avg(abs(r - mr - bkb * dc))::numeric, 1), round(avg(abs(r - mr - bhb * dc))::numeric, 1),
       round((avg(abs(r)) FILTER (WHERE c >= 40))::numeric, 1), round((avg(abs(r - mr)) FILTER (WHERE c >= 40))::numeric, 1),
       round((avg(abs(r - mr - bkb * dc)) FILTER (WHERE c >= 40))::numeric, 1),
       round((avg(abs(r)) FILTER (WHERE c < 20))::numeric, 1), round((avg(abs(r - mr)) FILTER (WHERE c < 20))::numeric, 1),
       round((avg(abs(r - mr - bkb * dc)) FILTER (WHERE c < 20))::numeric, 1)
FROM y GROUP BY GROUPING SETS ((k, h), (h, slot), (h)) ORDER BY 2, 1, 3;

-- 9. The seed with carbs, which replaces statement 5: its `path` lines plus the six sums of the carbs of the
--    anchor's last meal (carbs, carbs squared, carbs x change, x level, x change of the last 15 and 30 min). The
--    `period` line is the one of statement 5. Aggregates only; the output is personal and is never committed.
WITH g AS MATERIALIZED (
  SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
m AS MATERIALIZED (
  SELECT id, floor(extract(epoch FROM created_at AT TIME ZONE 'UTC') / 300)::bigint mb,
         extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr, carbs c
  FROM treatments WHERE created_at >= '2026-08-09' AND carbs > 0),
an AS MATERIALIZED (
  SELECT a.b, a.v, a.v - a3.v d15, a.v - a6.v d30, l.id, l.c,
         CASE WHEN l.hr >= 5 AND l.hr < 11 THEN 'breakfast' WHEN l.hr >= 11 AND l.hr < 17 THEN 'lunch' ELSE 'dinner' END slot,
         ((a.b - l.mb) / 6)::int k
  FROM g a JOIN g a3 ON a3.b = a.b - 3 JOIN g a6 ON a6.b = a.b - 6
       CROSS JOIN LATERAL (SELECT id, mb, hr, c FROM m WHERE m.mb <= a.b AND m.mb > a.b - 36 ORDER BY m.mb DESC LIMIT 1) l),
x AS (
  SELECT an.*, hh.h, t.v - an.v y
  FROM an CROSS JOIN (VALUES (30), (60), (90), (120)) hh(h) JOIN g t ON t.b = an.b + hh.h / 5)
SELECT 'path ' || slot || ' ' || (k * 30) || ' ' || h || ' ' || count(DISTINCT id) || ' ' || count(*) || ' ' ||
       round(sum(y)) || ' ' || round(sum(v)) || ' ' || round(sum(d15)) || ' ' || round(sum(d30)) || ' ' ||
       round(sum(c)) || ' ' || round(sum(c * c)) || ' ' || round(sum(c * y)) || ' ' || round(sum(c * v)) || ' ' ||
       round(sum(c * d15)) || ' ' || round(sum(c * d30))
FROM x GROUP BY slot, k, h ORDER BY 1;
