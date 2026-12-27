-- Which absorption shape describes the owner's real glucose after isolated meals (COB study of 2026-12-27, section 9).
--
-- Read-only: one SELECT, meant to run inside the Legacy database container without a terminal, with
--   PGOPTIONS='-c default_transaction_read_only=on -c statement_timeout=120000'
--   and @W@ (hours after the meal) and @K@ (factor on the stored sensitivity) replaced; main run 5 and 1.0.
-- Needs the owner's explicit authorisation each time. Only the aggregate rows below leave the database.
--
-- PROTOCOL, written after seeing only counts of meals and before any error was computed:
--   * Meals: insulin and carbs, 2026-08-09 to 2026-12-06, with the ratio and sensitivity stored at that moment, no other
--     carbs in the 4 h before, no other carbs or insulin in the @W@ h after, not extended, 90 % of the readings.
--     5 h and not 6 h: with 6 h the validation period keeps 2 breakfasts and 3 lunches.
--   * Calibration before 2026-11-06, validation from it on.
--   * Rise of the meal: glucose change minus the change the insulin explains (every dose of the last hours, Legacy's Fiasp
--     table stretched to the stored duration). Each model gives only the shape; its height is free and never negative.
--   * Error: root mean square per meal, mg/dL. Statistic: median over meals.
--   * A linear 4 h. B current curve (fibre stored as 0 since July, so it counts as 0). C1 one tau for every meal. C2 one
--     tau below and one above the median fat of the calibration. Control L: linear with a calibrated duration, to tell
--     a better shape from the mere fact of having been fitted. Every free value is chosen on the calibration only.
--   * C passes if, in validation, C1 or C2 (the better one in calibration) has a median error at least 10 % below A and
--     below B, the 95 % interval of both differences (2000 resamples of days) excludes 0, and it is not worse than A or
--     B in any slot nor in the low-fat meals.
--   * Secondary, cannot rescue a failed main run: 4 h, dinners at 6 h, sensitivity x 0.85 and x 1.15.
-- Exercise, basal drift and the own effect of fat and protein stay inside the rise: this ranks shapes of glucose, it
-- does not measure absorption.
-- RESULT, added after the run: C passed, but history_insulin_check.sql shows that this design ranks the insulin curve it
-- subtracts, not absorption. Do not use this file to choose a carb curve or its tau.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT (active_params::jsonb ->> 'dia_hours')::float / 5.0 sc
        FROM ml_training_data_v2 WHERE active_params IS NOT NULL ORDER BY feature_time DESC LIMIT 1),
act AS (SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / lim.sc) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
                   WHERE (m / lim.sc) >= p0.t AND (m / lim.sc) < p1.t) a
        FROM lim, generate_series(0, floor(300 * lim.sc)::int - 1) m),
cdf AS MATERIALIZED (SELECT array_agg(c ORDER BY m) arr, count(*)::int dia
  FROM (SELECT m, (coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER ())::float c FROM act) q),
g AS MATERIALIZED (SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
ev AS MATERIALIZED (SELECT (extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60)::float tm, insulin::float u FROM treatments WHERE insulin > 0),
m0 AS (SELECT id, created_at t0, (extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60)::float tm, carbs::float c, fat::float fat,
              fat::float + 0.5 * protein::float un, fiber::float fib, extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr,
              (calculation_trace::jsonb #>> '{applied_ratios,cr_g_per_u}')::float cr,
              (calculation_trace::jsonb #>> '{applied_ratios,effective_isf_mgdl_per_u}')::float * @K@ isf
  FROM treatments WHERE created_at >= '2026-08-09' AND insulin > 0 AND carbs > 0 AND coalesce(duration, 0) <= 10
    AND jsonb_typeof(calculation_trace::jsonb) = 'object' AND calculation_trace::jsonb ? 'applied_ratios'),
m1 AS (SELECT m0.*, CASE WHEN t0 < '2026-11-06' THEN 'A' ELSE 'B' END per,
              CASE WHEN hr >= 5 AND hr < 11 THEN '1des' WHEN hr >= 11 AND hr < 17 THEN '2com' ELSE '3cen' END slot,
              greatest(0.2, least(0.9, 0.7 - CASE WHEN fib >= 5 THEN fib / c ELSE 0 END - CASE WHEN un > 10 THEN un / 100 ELSE 0 END)) f,
              greatest(60, least(240, 90 + CASE WHEN un > 10 THEN 1.5 * un ELSE 0 END)) tl
  FROM m0 WHERE cr > 0 AND isf > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m0.id AND (o.insulin > 0 OR o.carbs > 0) AND o.created_at > m0.t0 AND o.created_at <= m0.t0 + @W@ * interval '1 hour')
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m0.id AND o.carbs > 0 AND o.created_at <= m0.t0 AND o.created_at > m0.t0 - interval '4 hour')),
m AS MATERIALIZED (SELECT m1.*, greatest(120, least(360, 3 * tl)) du FROM m1),
r0 AS MATERIALIZED (
  SELECT m.id, s.k * 5.0::float t, g1.v - g0.v + m.isf * i.x r, count(*) OVER (PARTITION BY m.id) n
  FROM m CROSS JOIN cdf JOIN g g0 ON g0.b = floor(m.tm / 5)::bigint CROSS JOIN generate_series(1, @W@ * 12) s(k)
       JOIN g g1 ON g1.b = g0.b + s.k
       CROSS JOIN LATERAL (SELECT coalesce(sum(ev.u * ((CASE WHEN m.tm - ev.tm + s.k * 5 >= cdf.dia THEN 1 ELSE cdf.arr[floor(m.tm - ev.tm + s.k * 5)::int + 1] END)
                                                      - cdf.arr[floor(m.tm - ev.tm)::int + 1])), 0) x
                           FROM ev WHERE ev.tm <= m.tm AND ev.tm > m.tm - cdf.dia) i),
r AS MATERIALIZED (SELECT id, t, r FROM r0 WHERE n >= 0.9 * @W@ * 12),
md(kind, p) AS (SELECT 'A', 240.0::float UNION ALL SELECT 'B', 0.0 UNION ALL SELECT 'L', x FROM generate_series(60, 900, 15) x UNION ALL SELECT 'C', x FROM generate_series(20, 300, 5) x),
sh AS (
  SELECT r.id, md.kind, md.p, r.r, CASE md.kind WHEN 'C' THEN 1 - exp(-r.t / md.p) * (1 + r.t / md.p)
         WHEN 'B' THEN (m.f * (1 - exp(-q.x / 40) * (1 + q.x / 40)) + (1 - m.f) * (1 - exp(-q.x / m.tl) * (1 + q.x / m.tl)))
                     / (m.f * (1 - exp(-m.du / 40) * (1 + m.du / 40)) + (1 - m.f) * (1 - exp(-m.du / m.tl) * (1 + m.du / m.tl)))
         ELSE least(1, r.t / md.p) END s
  FROM r JOIN m USING (id) CROSS JOIN LATERAL (SELECT least(r.t, m.du) x) q CROSS JOIN md),
e AS MATERIALIZED (
  SELECT id, kind, p, greatest(0, sum(r * s)) / sum(s * s) h,
         sqrt(greatest(0, sum(r * r) - greatest(0, sum(r * s)) ^ 2 / sum(s * s)) / count(*)) rm
  FROM sh GROUP BY id, kind, p),
mm AS MATERIALIZED (SELECT * FROM m WHERE id IN (SELECT id FROM r)),
fm AS (SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY fat) f FROM mm WHERE per = 'A'),
cal AS MATERIALIZED (
  SELECT e.kind, e.p, CASE WHEN GROUPING(mm.fat > fm.f) = 1 THEN 'ALL' WHEN mm.fat > fm.f THEN 'hi' ELSE 'lo' END grp,
         percentile_cont(0.5) WITHIN GROUP (ORDER BY e.rm) q
  FROM e JOIN mm USING (id) CROSS JOIN fm WHERE mm.per = 'A' GROUP BY e.kind, e.p, ROLLUP((mm.fat > fm.f))),
best AS MATERIALIZED (SELECT DISTINCT ON (kind, grp) kind, grp, p, q FROM cal ORDER BY kind, grp, q, p),
z AS MATERIALIZED (
  SELECT mm.id, mm.per, mm.slot, mm.t0::date d, CASE WHEN mm.fat > fm.f THEN 'hi' ELSE 'lo' END fg,
         ea.rm a, eb.rm b, el.rm l, e1.rm c1, e2.rm c2, ea.h / (mm.c * mm.isf / mm.cr) ha, e1.h / (mm.c * mm.isf / mm.cr) h1
  FROM mm CROSS JOIN fm JOIN e ea ON ea.id = mm.id AND ea.kind = 'A' JOIN e eb ON eb.id = mm.id AND eb.kind = 'B'
       JOIN best bl ON bl.kind = 'L' AND bl.grp = 'ALL' JOIN e el ON el.id = mm.id AND el.kind = 'L' AND el.p = bl.p
       JOIN best b1 ON b1.kind = 'C' AND b1.grp = 'ALL' JOIN e e1 ON e1.id = mm.id AND e1.kind = 'C' AND e1.p = b1.p
       JOIN best b2 ON b2.kind = 'C' AND b2.grp = CASE WHEN mm.fat > fm.f THEN 'hi' ELSE 'lo' END JOIN e e2 ON e2.id = mm.id AND e2.kind = 'C' AND e2.p = b2.p),
days AS MATERIALIZED (SELECT d, row_number() OVER (ORDER BY d) - 1 j, count(*) OVER () nd FROM (SELECT DISTINCT d FROM z WHERE per = 'B') q),
bt AS MATERIALIZED (
  SELECT s.i, percentile_cont(0.5) WITHIN GROUP (ORDER BY a) a, percentile_cont(0.5) WITHIN GROUP (ORDER BY b) b, percentile_cont(0.5) WITHIN GROUP (ORDER BY l) l,
         percentile_cont(0.5) WITHIN GROUP (ORDER BY c1) c1, percentile_cont(0.5) WITHIN GROUP (ORDER BY c2) c2
  FROM (SELECT i, ('x' || substr(md5(i || ':' || dd.j), 1, 7))::bit(28)::int % dd.nd pick FROM generate_series(1, 2000) i CROSS JOIN days dd) s
       JOIN days ON days.j = s.pick JOIN z ON z.d = days.d AND z.per = 'B' GROUP BY s.i),
o AS (
  SELECT 1 n, concat_ws('|', 'best', kind, grp, p, round(q::numeric, 1)) x FROM best
  UNION ALL SELECT 2, concat_ws('|', 'median', per, coalesce(slot, fg, 'ALL'), count(*),
      round((percentile_cont(0.5) WITHIN GROUP (ORDER BY a))::numeric, 1), round((percentile_cont(0.5) WITHIN GROUP (ORDER BY b))::numeric, 1),
      round((percentile_cont(0.5) WITHIN GROUP (ORDER BY l))::numeric, 1), round((percentile_cont(0.5) WITHIN GROUP (ORDER BY c1))::numeric, 1),
      round((percentile_cont(0.5) WITHIN GROUP (ORDER BY c2))::numeric, 1), 'share',
      round((percentile_cont(0.5) WITHIN GROUP (ORDER BY ha))::numeric, 2), round((percentile_cont(0.5) WITHIN GROUP (ORDER BY h1))::numeric, 2))
    FROM z GROUP BY GROUPING SETS ((per), (per, slot), (per, fg))
  UNION ALL SELECT 3, concat_ws('|', 'boot95', v.k, round((percentile_cont(0.025) WITHIN GROUP (ORDER BY v.x))::numeric, 2), round((percentile_cont(0.975) WITHIN GROUP (ORDER BY v.x))::numeric, 2))
    FROM bt CROSS JOIN LATERAL (VALUES ('c1-a', c1 - a), ('c1-b', c1 - b), ('c1-l', c1 - l), ('c2-a', c2 - a), ('c2-b', c2 - b), ('c2-l', c2 - l), ('l-a', l - a), ('b-a', b - a)) v(k, x) GROUP BY v.k
  UNION ALL SELECT 4, concat_ws('|', 'tau', p, round((percentile_cont(0.5) WITHIN GROUP (ORDER BY rm) FILTER (WHERE per = 'A'))::numeric, 1), round((percentile_cont(0.5) WITHIN GROUP (ORDER BY rm) FILTER (WHERE per = 'B'))::numeric, 1))
    FROM e JOIN mm USING (id) WHERE kind = 'C' AND p IN (40, 55, 70, 100, 150, 200, 300) GROUP BY p)
SELECT x FROM o ORDER BY n, x;
