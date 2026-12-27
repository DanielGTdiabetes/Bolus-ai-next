-- Does history.sql see absorption, or the insulin curve it subtracts? Post hoc diagnostic, added AFTER the main result.
-- Same conditions, meals and split as history.sql (5 h). @P@ is the insulin curve: 0 the stretched table of the main run,
-- otherwise the peak in minutes of the published exponential model with the stored duration (55 and 75: LoopDocs values
-- for Fiasp and for rapid-acting insulin in adults). Extra shape I: the insulin curve itself, that is, a meal that rises
-- exactly as the insulin lowers. If the best tau follows @P@, or I is as good as C, the test does not identify absorption.
WITH pts(t, y) AS (VALUES (0,0),(15,8),(30,25),(45,50),(60,75),(75,90),(90,98),(105,100),(120,95),(135,88),(150,78),
                          (165,65),(180,50),(195,38),(210,28),(225,20),(240,12),(255,7),(270,3),(285,1),(300,0)),
lim AS (SELECT (active_params::jsonb ->> 'dia_hours')::float / 5.0 sc
        FROM ml_training_data_v2 WHERE active_params IS NOT NULL ORDER BY feature_time DESC LIMIT 1),
pk AS (SELECT q.*, 2 * q.ti / q.dd aa FROM (SELECT 300 * sc dd, greatest(@P@, 1) * (1 - greatest(@P@, 1) / (300 * sc)) / (1 - 2 * greatest(@P@, 1) / (300 * sc)) ti FROM lim) q),
act AS (SELECT m, (SELECT p0.y + (p1.y - p0.y) * ((m / lim.sc) - p0.t) / 15.0 FROM pts p0 JOIN pts p1 ON p1.t = p0.t + 15
                   WHERE (m / lim.sc) >= p0.t AND (m / lim.sc) < p1.t) a
        FROM lim, generate_series(0, floor(300 * lim.sc)::int - 1) m),
cdf AS MATERIALIZED (SELECT array_agg(CASE WHEN @P@ = 0 THEN c ELSE (1 - aa) * ((m * m / (ti * dd * (1 - aa)) - m / ti - 1) * exp(-m / ti) + 1) / (1 - aa + (1 + aa) * exp(-dd / ti)) END ORDER BY m) arr, count(*)::int dia
  FROM (SELECT m, (coalesce(sum(a) OVER (ORDER BY m ROWS BETWEEN UNBOUNDED PRECEDING AND 1 PRECEDING), 0) / sum(a) OVER ())::float c FROM act) q CROSS JOIN pk),
g AS MATERIALIZED (SELECT floor(extract(epoch FROM measured_at) / 300)::bigint b, avg(glucose_mgdl)::float v
  FROM glucose_readings WHERE validation_status = 'accepted' GROUP BY 1),
ev AS MATERIALIZED (SELECT (extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60)::float tm, insulin::float u FROM treatments WHERE insulin > 0),
m0 AS (SELECT id, created_at t0, (extract(epoch FROM created_at AT TIME ZONE 'UTC') / 60)::float tm, fat::float fat,
              extract(hour FROM (created_at AT TIME ZONE 'UTC') AT TIME ZONE 'Europe/Madrid') hr,
              (calculation_trace::jsonb #>> '{applied_ratios,cr_g_per_u}')::float cr,
              (calculation_trace::jsonb #>> '{applied_ratios,effective_isf_mgdl_per_u}')::float isf
  FROM treatments WHERE created_at >= '2026-08-09' AND insulin > 0 AND carbs > 0 AND coalesce(duration, 0) <= 10
    AND jsonb_typeof(calculation_trace::jsonb) = 'object' AND calculation_trace::jsonb ? 'applied_ratios'),
m AS MATERIALIZED (SELECT m0.*, CASE WHEN t0 < '2026-11-06' THEN 'A' ELSE 'B' END per,
              CASE WHEN hr >= 5 AND hr < 11 THEN '1des' WHEN hr >= 11 AND hr < 17 THEN '2com' ELSE '3cen' END slot
  FROM m0 WHERE cr > 0 AND isf > 0
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m0.id AND (o.insulin > 0 OR o.carbs > 0) AND o.created_at > m0.t0 AND o.created_at <= m0.t0 + interval '5 hour')
    AND NOT EXISTS (SELECT 1 FROM treatments o WHERE o.id <> m0.id AND o.carbs > 0 AND o.created_at <= m0.t0 AND o.created_at > m0.t0 - interval '4 hour')),
r0 AS MATERIALIZED (
  SELECT m.id, s.k * 5.0::float t, g1.v - g0.v dg, g1.v - g0.v + m.isf * i.x r,
         CASE WHEN s.k * 5 >= cdf.dia THEN 1 ELSE cdf.arr[s.k * 5 + 1] END fi, count(*) OVER (PARTITION BY m.id) n
  FROM m CROSS JOIN cdf JOIN g g0 ON g0.b = floor(m.tm / 5)::bigint CROSS JOIN generate_series(1, 60) s(k) JOIN g g1 ON g1.b = g0.b + s.k
       CROSS JOIN LATERAL (SELECT coalesce(sum(ev.u * ((CASE WHEN m.tm - ev.tm + s.k * 5 >= cdf.dia THEN 1 ELSE cdf.arr[floor(m.tm - ev.tm + s.k * 5)::int + 1] END)
                                                      - cdf.arr[floor(m.tm - ev.tm)::int + 1])), 0) x
                           FROM ev WHERE ev.tm <= m.tm AND ev.tm > m.tm - cdf.dia) i),
r AS MATERIALIZED (SELECT * FROM r0 WHERE n >= 54),
md(kind, p) AS (SELECT 'A', 240.0::float UNION ALL SELECT 'I', 0.0 UNION ALL SELECT 'C', x FROM generate_series(20, 200, 5) x),
sh AS (SELECT r.id, md.kind, md.p, r.r, CASE md.kind WHEN 'C' THEN 1 - exp(-r.t / md.p) * (1 + r.t / md.p)
              WHEN 'I' THEN r.fi ELSE least(1, r.t / md.p) END s
       FROM r CROSS JOIN md),
e AS MATERIALIZED (SELECT id, kind, p, sqrt(greatest(0, sum(r * r) - greatest(0, sum(r * s)) ^ 2 / sum(s * s)) / count(*)) rm FROM sh GROUP BY id, kind, p),
mm AS MATERIALIZED (SELECT id, per, slot, fat FROM m WHERE id IN (SELECT id FROM r)),
fm AS (SELECT percentile_cont(0.5) WITHIN GROUP (ORDER BY fat) f FROM mm WHERE per = 'A'),
tg AS MATERIALIZED (SELECT mm.*, x.grp FROM mm CROSS JOIN fm CROSS JOIN LATERAL (VALUES ('ALL'), (mm.slot), (CASE WHEN mm.fat > fm.f THEN 'hi' ELSE 'lo' END),
              (mm.slot || CASE WHEN mm.fat > fm.f THEN ' hi' ELSE ' lo' END)) x(grp)),
cal AS (SELECT tg.per, tg.grp, e.kind, e.p, count(*) n, percentile_cont(0.5) WITHIN GROUP (ORDER BY e.rm) q FROM e JOIN tg USING (id) GROUP BY 1, 2, 3, 4),
o AS (SELECT DISTINCT ON (per, grp, kind) concat_ws('|', 'fit', per, grp, n, kind, p, round(q::numeric, 1)) x FROM cal ORDER BY per, grp, kind, q, p)
SELECT x FROM o
UNION ALL SELECT concat_ws('|', 'rise', t, round((percentile_cont(0.5) WITHIN GROUP (ORDER BY dg))::numeric), round((percentile_cont(0.5) WITHIN GROUP (ORDER BY r - dg))::numeric)) FROM r WHERE t IN (60, 120, 180, 240, 300) GROUP BY t
ORDER BY 1;
