# ADR 0079: modo enfermo y modo alcohol

- Estado: **aceptado e implementado el 2026-12-06** (pruebas JVM y de
  dispositivo de las clases tocadas; véase «Pruebas»)
- Fecha: 2026-12-06
- Fase y criterio de aceptación: LF-028 «Modo enfermo» y la herramienta
  `set_temp_mode` del bot («Modos temporales») del inventario funcional
- Responsables de decisión: el propietario. Preguntado cómo debían funcionar
  los modos temporales, respondió el 2026-12-06: «propon segun informacion que
  encuentres de datos fiables como deberian de actuar de vrrdad esos modos y lo
  implemnetas». Claude, la propuesta a partir de las guías citadas y lo técnico.
  Después, el mismo día: «ten encuenta que no medinmos cetonas ( si no son con
  un test externo) y no trabajamos con nmo/L utilizamos mg/dL» y «realmente hay
  un selector de mg/dL a mmol/L en ajustes pero nosotros siempre lo tenemos en
  mg/dL (estamos en España)» (sección «Sin medidor de cetonas, orina y mg/dL»)
- Evidencia clínica requerida: las guías publicadas de la sección «Fuentes».
  Las reglas son **candidatas** con validación pendiente
  (`guideline-sick-day-alcohol-candidate-v1`, `validation=pending`); todo
  resultado lleva `usableForTreatment = false` y Next sigue sin autoridad de
  tratamiento (AGENTS.md §3 y §7). `bolus_ai` sigue siendo el único que
  escribe en Dexcom y Nightscout
- Fuente de Legacy: `bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487`, solo lectura (sección
  «Auditoría de Legacy»)
- Amplía: ADR 0031 (otra regla de modo en Bolo), ADR 0036 y 0044 (registros de
  dosis y comidas), ADR 0053 (avisos locales), ADR 0059 y 0071 a 0074
  («Comprobar ISF», Autosens y la dosis diaria habitual)

## Contexto

`bolus_ai` tiene un modo enfermo, un modo «deporte» del bot y un modo alcohol.
El inventario funcional (LF-028 y la fila «Modos temporales» del bot) los
dejaba sin cubrir porque Legacy no tiene reglas clínicas que portar: sus
modos casi no cambian nada (sección siguiente). El propietario pidió que los
modos hagan lo que las guías fiables dicen que deben hacer y que se
implementen.

El propietario es adulto, con plumas (múltiples dosis diarias, sin bomba).

## Auditoría de Legacy

SHA `e48c4ab896751091f323379b17c6211aff793487`, leído sin modificar:

- `frontend/src/lib/sickModePolicy.js:10-17`: el modo enfermo y el modo
  deporte del bot son «context flag only»: no cambian ninguna dosis. El texto
  «+20 % ratios» de su interfaz no corresponde a ningún cálculo.
- `backend/app/services/bolus_engine.py:353-357`: el modo alcohol solo
  desactiva el redondeo Techne. Next no tiene Techne: no hay nada que portar.
- `frontend/src/hooks/useBolusCalculator.js:178-181`: con alcohol, la segunda
  dosis del dual pasa a 240 min. El literal no tiene procedencia clínica: **no
  se porta**; el dual de Next no cambia con el modo alcohol.
- `frontend/src/hooks/useBolusCalculator.js:295`: la nota «Alcohol Detected.».
  Next muestra en su lugar el aviso del modo y su consejo.
- `backend/app/services/autosens_service.py:268` y `:279-281`: las
  anotaciones con «alcohol», «sick» o «enfermedad» excluyen del Autosens la
  glucosa de las 600 min siguientes, y el alcohol alarga la absorción a
  480 min. Ya están portadas en `LocalAutosensRules` (ADR 0071).
- `backend/app/services/isf_analysis_service.py:251-255`: esas mismas palabras
  excluyen el tratamiento del análisis de ISF. Ya están portadas en
  `IsfCheck` (ADR 0059).
- `backend/app/services/learning_service.py:220-227`: el aprendizaje también
  las excluye. Next no tiene aprendizaje (LF-018, PR #134): solo se anota.

Por tanto, las reglas de dosis de este ADR **no vienen de Legacy** sino de las
guías siguientes. Lo que sí se porta de Legacy es la exclusión de los
registros hechos con un modo activo.

## Fuentes

Leídas el 2026-12-06:

1. DAFNE, «Sick day rules», G01.002 v1, mayo de 2018 (adultos con múltiples
   dosis):
   <https://www.chelwest.nhs.uk/services/medicine/links/DAFNESickdayrules2018.pdf>.
   Cetonas < 1,5 mmol/L: enfermedad leve, ratio y correcciones habituales,
   medir cada 4–6 h; cetonas ≥ 1,5 con glucosa sobre objetivo: medir cada 2 h,
   10 % de la dosis diaria total (TDD) con cetonas 1,5–3,0 y 20 % con más de
   3,0, cada 2 h, más el bolo habitual de la comida; TDD «típica»; nunca dejar
   la basal; valorar +1–2 U de basal si dura más de un día; al menos 100 ml de
   líquido por hora; hospital si los vómitos persisten.
2. TREND-UK, «Type 1 diabetes: what to do when you are ill», febrero de 2018:
   <https://www.chelwest.nhs.uk/services/medicine/links/TRENDsickdayrulestype1diabetes.pdf>.
   Medir cetonas con glucosa por encima de 11 mmol/L; 1,6–2,9 contactar con el
   equipo, ≥ 3 ayuda urgente; tabla por TDD (hasta 14 U: 1/2 U; 15–24: 2/4;
   25–34: 3/6; 35–44: 4/8; 45–54: 5/10; más de 54: contactar con el equipo).
   Su escalera de +2/+4/+6 U con cetonas < 1,5 difiere de DAFNE: se sigue a
   DAFNE.
3. NHS Scotland, My Diabetes My Way, «Sick day guidance for type 1 diabetes»,
   actualizada el 2025-04-11:
   <https://mydiabetesmyway.scot.nhs.uk/resources/internal/sick-day-guidance-for-type-1-diabetes/>.
   Ejemplo: TDD 20 + 4 + 6 + 8 = 38 U; 10 % = 3,8 → 4 U; 20 % = 7,6 → 8 U;
   «esperar siempre 2 horas entre dosis». Su tabla 1 equipara las tiras de
   orina a las bandas de sangre. Su apartado «Advice if you have no way to
   measure ketones» (página actualizada el 11-04-2025), para quien se pone
   cuatro o más inyecciones al día: con glucosa por encima de 12 mmol/L
   (216 mg/dL), una dosis STAT extra del 10 % de la TDD, al menos 2 h después
   de la última insulina rápida; si la glucosa sigue alta, correcciones en las
   comidas o cada unas 4 h; medir la glucosa cada 2–4 h, pedir consejo médico
   para medir cetonas y urgencias si hay vómitos, dolor abdominal fuerte o
   deshidratación.
4. ISPAD 2022, cap. 13, Phelan et al., Pediatr Diabetes 2022;23:912-925,
   doi:10.1111/pedi.13415, tabla 2 (**pediátrica**; solo como apoyo): con
   cetonas y glucosa normal o baja, hidratos y líquidos con el bolo habitual y
   corrección cuando suba la glucosa.
5. Leeds Teaching Hospitals, «Alcohol and type 1 diabetes», LN 004644,
   revisado el 2025-11-19:
   <https://www.leedsth.nhs.uk/patients/resources/alcohol-and-type-1-diabetes/>.
   No usar corrección tras beber alcohol por el riesgo de hipoglucemia tardía;
   basal una vez al día: 20–30 g de hidratos antes de dormir sin insulina;
   basal dos veces al día: la siguiente basal un 10–20 % menor; vigilar la
   glucosa 24 h; el glucagón es menos eficaz tras el alcohol.
6. HSE Ireland, «Alcohol and drugs»:
   <https://www.hse.ie/conditions/type-1-diabetes/living-with/alcohol-drugs/>.
   La hipoglucemia puede llegar hasta 24 h después.
7. White 2017, Am J Lifestyle Med, PMC6125008
   (<https://www.ncbi.nlm.nih.gov/pmc/articles/PMC6125008/>): hipoglucemias
   tardías la mañana siguiente a beber por la noche.

## Decisión

### Modo enfermo

1. Interruptor en Bolo (tarjeta «Modo enfermo y alcohol») con el instante en
   que se activó, guardado en `temporary-modes.db`; sigue activo hasta que se
   desactiva. Inicio muestra «Modo enfermo activado desde …» y el botón lleva
   a Bolo.
2. Con el modo activo, Bolo pregunta por un test externo de cetonas:
   «Sin medir» (por defecto), «En sangre» (valor en mmol/L, la unidad de los
   medidores de cetonas) o «En orina (tira)» («Negativo o trazas», «+», «++»,
   «+++», «++++»). **Sin medir nunca es 0**. Con glucosa utilizable por encima
   de 198 mg/dL aparece «si tienes tiras o medidor, mide las cetonas». El
   instante de la medida es el momento en que se anota, como la glucosa escrita
   a mano (ADR 0024); un test de más de 2 h o posterior al cálculo cuenta como
   sin medir. Un valor de sangre que no es un número bloquea la corrección con
   su causa. Sin medir, se aplica la sección «Sin medidor de cetonas».
3. Cetonas < 1,5 en sangre, u orina negativa o con trazas: cálculo habitual (comida + corrección por ISF), sin nada
   añadido (DAFNE, enfermedad leve).
4. Cetonas de 1,5 a 3,0 en sangre, u orina «+» o «++», con glucosa
   utilizable **por encima** de 198 mg/dL (11 mmol/L): suplemento del 10 % de
   la TDD; por encima de 3,0, u orina «+++» o «++++»: 20 % (DAFNE 2018 y
   NHS Scotland, tabla 1). En esas
   bandas el suplemento **sustituye** a la corrección por ISF; la parte de la
   comida no cambia. El IOB no reduce el suplemento; el paso de redondeo y el
   bolo máximo del perfil sí se aplican (el aviso del máximo es el de
   siempre). El límite de corrección máxima no se aplica al suplemento.
5. Intervalo: si el registro de dosis tiene un suplemento de hace menos de
   2 h, no hay suplemento nuevo y se dice a qué hora será posible. Desde el
   ADR 0082 (2026-12-06) espera también 2 h desde cualquier insulina rápida
   anotada, no solo desde un suplemento. La dosis
   anotada desde Bolo guarda el suplemento que llevaba
   (`insulin-doses.db` v4, columna `sick_supplement`) y cuenta en el IOB como
   cualquier bolo.
6. Cetonas ≥ 1,5 (u orina «+» o más) con glucosa ≤ 198 mg/dL o sin glucosa utilizable: sin
   suplemento, con el consejo «toma hidratos y líquidos para poder ponerte
   insulina» (ISPAD 2022, tabla 2, pediátrica). Sin glucosa utilizable el
   suplemento no se calcula (fail closed).
7. Avisos: cetonas de 3,0 o más en sangre, u orina «+++» o «++++», «Riesgo
   alto de cetoacidosis: busca ayuda urgente» (TREND-UK, «3 mmol/L or higher»;
   el 20 % en sangre sigue empezando por encima de 3,0, como en DAFNE); de 1,5
   a menos de 3,0, u orina «+» o «++», «contacta con tu equipo» (TREND-UK). TDD por encima de 54 U: el
   suplemento es el porcentaje de DAFNE y se avisa de confirmarlo con el
   equipo (la tabla de TREND-UK acaba en 54 U).
8. TDD: la «dosis diaria habitual» de Ajustes → Cálculo (la misma de
   Autosens; DAFNE pide la TDD «típica»); sin ella, la media de los últimos
   7 días de bolos y basal de los registros del teléfono, con el mismo código
   del motor que el ISF dinámico (`DynamicIsf.dailyTotals`). Cada día contado
   debe tener basal anotada; si no, la media sería solo de bolos y el
   suplemento saldría corto: se bloquea con su causa. TDD desconocida:
   corrección bloqueada con la causa. La TDD y su origen van en el desglose y
   en la auditoría, no en la tarjeta.
9. Consejos (solo texto, nada se aplica): no dejar nunca la basal; si dura más
   de un día, valorar con el equipo +1–2 U de basal; medir glucosa y cetonas
   cada 2 h (cada 4–6 h con cetonas < 1,5); 100 ml de líquido por hora;
   hospital si se vomita o no se puede beber.
10. Recordatorio local «Mide glucosa y cetonas.» cada 2 h desde que se activó
    el modo, mientras siga activo (canal «Modo enfermo»; una alarma inexacta
    sin permisos nuevos; abrir el aviso lleva a Bolo; abrir Next vuelve a
    programarlo tras un reinicio del teléfono).

### Sin medidor de cetonas, orina y mg/dL

El propietario no mide cetonas salvo con un test externo y trabaja en mg/dL
(decisión citada arriba). Por eso:

1. **Sin medidor** (test «Sin medir»), con glucosa utilizable estrictamente
   por encima de 216 mg/dL (12 mmol/L × 18): una dosis STAT del 10 % de la TDD
   sustituye a la corrección por ISF (NHS Scotland, «no way to measure
   ketones»), solo si la última insulina rápida de cualquier tipo del registro
   de dosis fue hace al menos 2 h (el mismo dato de «último bolo» del aviso de
   apilamiento, ADR 0033). Último bolo desconocido: retenida con su causa,
   nunca supuesta; registro empezado hace menos de 2 h y sin dosis: calcula con
   lo que tiene (ADR 0055). El IOB no la reduce; el bolo máximo sí se aplica;
   la comida no cambia.
2. Se pone **una vez por episodio**: si ya hay un suplemento anotado desde que
   se activó el modo enfermo, vuelve la corrección habitual por ISF (con su
   IOB) y el aviso de que ya se puso (la guía: «take additional insulin as
   correction doses»). Último suplemento desconocido: retenida con su causa.
3. Consejo de este camino: medir la glucosa cada 2–4 h, pedir que midan las
   cetonas y urgencias si hay vómitos, dolor fuerte de barriga o
   deshidratación. Entre 198 y 216 mg/dL sin cetonas: corrección habitual y
   «si tienes tiras o medidor, mide las cetonas».
4. Códigos: `sick.no_meter.stat_applied`, `sick.no_meter.stat_already_given`,
   `sick.no_meter.last_dose_too_recent`, `sick.no_meter.last_dose_unknown` y
   `sick.advice.no_meter`. La dosis STAT se guarda como suplemento en
   `insulin-doses.db`, que es lo que marca el episodio.
5. **Orina**: las bandas de arriba; misma validez de 2 h, mismo intervalo de
   2 h entre suplementos y misma condición de glucosa por encima de
   198 mg/dL. La petición (`sick.ketones=blood:<valor>` o
   `urine:<nivel>`) y la auditoría (`modes.sick.ketones=blood_mmol_l:<valor>`,
   `urine:<nivel>` o `none`) dicen qué test y qué valor se usaron.
6. **mg/dL**: ninguna glucosa se muestra en mmol/L en los textos de los modos;
   solo el valor de cetonas en sangre lleva mmol/L. Los umbrales de 198 y
   216 mg/dL se comparan solo con glucosa en mg/dL y nunca se convierten, como
   Autosens y «Comprobar ISF». Si la glucosa o el perfil están en mmol/L, el
   modo enfermo bloquea la corrección con `sick.glucose_unit_not_mg_dl` y la
   pantalla dice «Los ajustes están en mmol/L: el modo enfermo no convierte
   unidades». El modo alcohol no usa umbral y no cambia (con mmol/L la
   corrección ya se bloquea sin modos, como antes).

### Modo alcohol

1. Interruptor en Bolo con su instante; termina solo a las 24 h (Leeds, HSE) o
   al desactivarlo. Inicio muestra «Modo alcohol hasta …».
2. Mientras está activo, una corrección positiva por ISF **no se suma**
   (Leeds) y el resultado dice cuántas unidades se han dejado fuera; una
   corrección negativa (glucosa por debajo del objetivo) se aplica igual. La
   comida y el dual no cambian (el 240 min de Legacy no se porta).
3. Consejos (solo texto): riesgo de hipoglucemia tardía hasta 24 h; comer
   hidratos al beber y medir antes de dormir.
4. Con los dos modos activos, el alcohol retiene también el suplemento por
   cetonas, con su causa: ninguna fuente combina ambos casos y la de alcohol
   prohíbe la corrección.

### Ambos modos

- Las dosis y comidas anotadas con un modo activo lo llevan
  (`insulin-doses.db` v4 y `meal-log.db` v3, columna `modes`). «Comprobar ISF»
  y Autosens las leen como si su nota llevara «sick» o «alcohol», así que se
  aplican las exclusiones de Legacy ya portadas con su SHA (600 min de
  exclusión del Autosens, absorción de 480 min con alcohol y la lista de
  palabras de `IsfCheck`).
- El modo «deporte» del bot no se porta: en Legacy no hace nada y la
  reducción por ejercicio del ADR 0031 cubre ese uso.
- Con los dos modos desactivados, la petición, su huella, el resultado y la
  auditoría son los de antes **byte a byte** (prueba con los hashes capturados
  en `origin/main`). Con un modo activo la petición usa el códec v8 con la
  sección `modes`, y la auditoría el códec de resultado v5 con las líneas
  `modes.*` (regla, validación, decisión, cetonas, fracción, TDD con origen y
  días, suplemento, hora posible y corrección retenida por alcohol). La
  versión del motor y su `ruleSetId` no cambian; las reglas de los modos se
  identifican con `modes.rule_set=guideline-sick-day-alcohol-candidate-v1`.
- Si `temporary-modes.db` no se puede leer, los modos son desconocidos, nunca
  «desactivados»: Bolo no calcula y muestra la causa junto a los
  interruptores; Inicio lo indica.
- `temporary-modes.db` entra en la copia local (ADR 0070) y en Diagnóstico;
  durante la instrumentación no se abre la base real ni se programa la alarma
  real (`TemporaryModeGuard`).

## Elecciones que las fuentes no fijan

1. 11 mmol/L se escribe como 198 mg/dL (11 × 18); el repositorio no tiene
   conversión de unidades. Se exige glucosa **estrictamente** por encima.
   DAFNE dice «normalmente > 13»; se toma el 11 de TREND-UK, el más bajo.
2. Las cetonas valen 2 h (el intervalo de nueva medida de DAFNE); después, o
   si su instante es posterior al cálculo, cuentan como sin medir.
3. El instante de las cetonas es el de escribirlas; no hay selector de hora.
4. El tope de IOB y la reducción por ejercicio siguen aplicándose al
   suplemento como a cualquier corrección; la corrección máxima no, porque el
   suplemento no es una corrección por ISF; el bolo máximo sí.
5. Un suplemento anterior de instante desconocido (registro sin leer o sin
   empezar) retiene el suplemento; un registro empezado hace menos de 2 h y
   sin suplementos vale por el tiempo que lleva.
6. La media semanal exige basal anotada en cada día contado.
7. La tabla de TREND-UK se comprueba en sus filas de 10, 20, 30, 40 y 50 U;
   por encima de 54 U se calcula el porcentaje de DAFNE con aviso.
8. Con ambos modos activos, el alcohol retiene el suplemento.
9. El recordatorio va cada 2 h desde que se activó el modo, no desde el último
   suplemento anotado: DAFNE pide medir cada 2 h durante la enfermedad con
   cetonas y no solo tras un suplemento, y así no depende de anotar la dosis
   en Next mientras `bolus_ai` es quien registra.
10. El suplemento guardado en el registro es el importe antes de redondear.
11. Modos de la tienda desconocidos: Bolo no calcula (fail closed), en lugar
    de calcular como si estuvieran desactivados.
12. 12 mmol/L se escribe como 216 mg/dL (12 × 18), estrictamente por encima.
13. El camino sin medidor solo se aplica con «Sin medir» (o un valor en blanco
    o una tira sin leer); un test de más de 2 h o posterior al cálculo pide un
    test nuevo y deja la corrección habitual, porque quien lo hizo tiene con qué
    medir.
14. «Una vez por episodio»: la guía da una sola dosis STAT y después
    correcciones; el episodio empieza al activar el modo enfermo y lo marca un
    suplemento anotado desde entonces.
15. Con la dosis STAT retenida por la última insulina rápida (menos de 2 h),
    no se suma corrección: la guía pide esperar 2 h desde esa dosis.
16. Con alcohol activo, la dosis STAT también se retiene, como el suplemento.
17. Con glucosa o perfil en mmol/L, el modo enfermo bloquea la corrección (no
    la retiene a 0): sin modos esa corrección ya se bloquea por la unidad, y
    retenerla a 0 calcularía un total que hoy no se calcula.
18. La equivalencia de las tiras de orina («+»/«++» = 1,5–3,0 y
    «+++»/«++++» = más de 3,0) es la de DAFNE 2018 y la tabla 1 de NHS
    Scotland; las trazas cuentan como negativo.

## Pruebas

- Motor: `CandidateTemporaryModesTest` (identidad con los modos apagados, el
  ejemplo de NHS Scotland, filas de TREND-UK, límites 1,5 / 3,0 / 198 mg/dL,
  cetonas en blanco, antiguas, futuras e ilegibles, glucosa no utilizable, TDD
  ausente, intervalo, alcohol con corrección positiva y negativa, 24 h,
  códec v8, `SickDayTddRule`, dosis STAT sin medidor (216 mg/dL, 2 h desde la
  última insulina, último bolo desconocido, una por episodio, TDD, alcohol,
  test antiguo), tiras de orina y glucosa en mmol/L).
- Registros: `DoseLedgerTest` y `MealLogTest` (modos y suplemento, corrección
  que los conserva); `SqliteDoseLedgerDeviceTest` (v4, migración desde v1, v2
  y v3) y `SqliteMealLogDeviceTest` (v3, desde v1 y v2).
- App: `TemporaryModesIntegrationTest` (auditoría byte a byte con los modos
  apagados, flujo con suplemento y auditoría v5, alcohol y su fin, cetonas,
  último suplemento, TDD y su causa, exclusión en los análisis, interruptores
  y recordatorio, textos sin nombres de otras apps);
  `SqliteTemporaryModeStoreDeviceTest` (tienda, esquema, archivo ajeno o
  posterior y barrera de instrumentación); `LocalBackupStoresTest`.

## Consecuencias

- LF-028 y la fila «Modos temporales» del bot quedan cubiertas, con las
  diferencias frente a Legacy descritas arriba: Next sí cambia la dosis según
  las guías citadas; no porta el 240 min del dual ni el modo deporte.
- Las reglas siguen siendo candidatas y necesitan validación clínica antes de
  cualquier uso terapéutico.
