# ADR 0060: «Estadísticas» de glucosa desde el registro local de Dexcom

- Estado: **aceptado e implementado el 2026-12-05** (pruebas del módulo y JVM;
  la prueba de dispositivo está escrita y no se ha ejecutado, véase «Pruebas»)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: cobertura funcional del caso de uso del bot
  «Estado (glucosa, IOB, COB) y estadísticas (tiempo en rango, media)», que el
  propietario marcó «conservar» el 2026-12-04 (LF-026, «Casos de uso del bot»).
  La parte de estado ya estaba en Inicio; aquí se cubre `/stats`
- Responsables de decisión: el propietario conservó el caso de uso; Claude, lo
  técnico (delegación del 2026-11-28). Los límites del rango los declara el
  usuario; no hay valor por defecto
- Evidencia clínica requerida: ninguna nueva. Es información sobre lecturas
  pasadas; no entra en ningún cálculo, dosis, aviso ni predicción. Las fórmulas
  son las observadas en Legacy, como regla candidata
  (`candidate_rule_not_treatment_authority`, `usableForTreatment = false`)
- Numeración: 0059 y 0061 están reservados para otras entregas en curso

## Contexto

`/stats [horas]` del bot de `bolus_ai` responde con la media y el tiempo en
rango de las lecturas de Nightscout de las últimas horas. Next no tenía nada
equivalente. Telegram no se porta (decisión del 2026-12-04), así que el caso de
uso pasa a una pantalla local que lee las lecturas de Dexcom guardadas en el
móvil, sin red.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-05). Copia temporal fuera del repositorio, en
detached y con el push deshabilitado. No se ejecutó la aplicación, ni se llamó
a NAS, Render, Nightscout o Telegram. Fuentes en `docs/LEGACY_SOURCE_MAP.md`
§23.

1. **Comando.** `bot/service.py::tool_wrapper_stats`: `/stats` sin argumento son
   24 h; con un entero, esas horas; un argumento que no es entero (`abc`, `2.5`)
   vuelve a 24 h en silencio; `0` y negativos se aceptan tal cual.
2. **Cálculo.** `bot/tools.py::get_nightscout_stats(range_hours=24)`:
   - pide a Nightscout las entradas `sgv` con fecha entre `ahora − horas` y
     `ahora`, ambos incluidos, como mucho `horas × 12 + 60` entradas;
   - toma los valores no nulos; cada entrada cuenta una vez, sin ponderar por
     tiempo y sin quitar repetidas;
   - sin valores: `quality = "empty"`, media y tiempo en rango `None`, bajas y
     altas `0`;
   - con valores: `lows` = valores `< 70`; `highs` = `> 250`;
     `tir_pct = round(n(70 ≤ v ≤ 180) / n × 100, 1)`;
     `avg_bg = round(media, 0)`; mínimo y máximo; `sample_size = n`;
     `quality = "live"`. `round` de Python redondea el valor binario exacto,
     con empates al par.
3. **Respuesta.** `_exec_tool` solo escribe `📊 **Stats (24h)**` y
   `Avg: … | TIR: …%`. Sin lecturas responde literalmente
   `Avg: None | TIR: None%`. Bajas, altas, mínimo, máximo y número de lecturas
   solo los ve el modelo de lenguaje cuando usa la herramienta (su descripción
   habla de 24 o 168 h, y el prompt la usa con 9 h para «qué tal la noche»).
4. **Procedencia de los límites.** 70, 180 y 250 mg/dL son literales del código,
   sin referencia ni ajuste del usuario. El rango de la web (`ForecastPage`) y
   los avisos (ADR 0053) usan otros números.
5. **Sin cobertura.** Legacy no mira si faltan lecturas: un día con dos lecturas
   da un porcentaje igual de rotundo que uno completo.
6. **Defectos observados** (sin efecto en Next): repetidas que cuentan dos veces;
   con más entradas que el límite (`horas × 12 + 60`), Nightscout devuelve las
   más recientes y el resto del periodo se pierde sin aviso; la respuesta vacía
   muestra `None`.

## Decisión

1. **Regla común.** `shared/dexcom-g7-payload` (`GlucoseStatistics.kt`) contiene
   `ComputeGlucoseStatistics`, puro y sin reloj: recibe la
   `GlucoseChartPresentation` que ya usan las gráficas (ADR 0023 y 0046) y unos
   `GlucoseStatsThresholds`. Media, mínimo, máximo, número de lecturas y las
   tres cuentas siguen la fórmula y el redondeo de Legacy, también con empates
   (la décima se decide sobre la mantisa, sin multiplicar). `GlucoseStatisticsRules`
   fija `LEGACY_SHA`, `RULE_VERSION` y el estado de validación. El módulo sigue
   sin dependencias y se reutiliza en iOS.
2. **Límites declarados, sin valor por defecto** (patrón de Suministros,
   ADR 0052, y decisiones D1/D2 del ADR 0046). Los 70, 180 y 250 de Legacy no se
   copian. El formulario «Límites» tiene tres campos en mg/dL y un «Guardar»:
   «Rango: desde», «Rango: hasta» y «Muy altas: por encima de». En blanco, sin
   límite. Solo se comprueba la estructura: números enteros mayores que cero,
   el rango con sus dos extremos o ninguno y «desde» menor que «hasta». No se
   inventan cotas «razonables».
   - Tiempo en rango: lecturas con `desde ≤ v ≤ hasta` (inclusivo, como Legacy).
   - Por debajo: lecturas `< desde`. En Legacy son dos literales que coinciden
     (70); en Next es el mismo límite. Ver la decisión pendiente E1.
   - Muy altas: lecturas `> límite`.
   - Sin el límite que necesita, la cifra dice «sin rango declarado» o «sin
     límite declarado», sin número. Media, mínimo, máximo y lecturas no
     necesitan ningún límite y se muestran siempre que hay lecturas.
   - Unos límites guardados que no se pueden leer o que no cumplen la estructura
     se muestran como tales («no se pueden usar (código)»), nunca como «sin
     límite».
   - Se guardan en una preferencia privada del móvil (`glucose-stats`), con
     `commit()` y sin copia de seguridad ni sincronización. No son ajustes del
     perfil ni entran en ningún cálculo.
3. **Lecturas y huecos.**
   - Solo cuentan las lecturas que la presentación de las gráficas muestra: las
     repetidas o en conflicto en el mismo instante, las que están fuera del
     intervalo del productor y las medidas después de su propia recepción se
     cuentan aparte y se dice cuántas son (diferencia con Legacy, que cuenta
     cada entrada). Una lectura posterior a ahora queda fuera del periodo.
   - La cobertura es el tiempo del periodo fuera de los huecos que ya informa la
     presentación (más de 7 min sin lectura, `GAP_THRESHOLD_MS`). Se muestra
     siempre: «Cobertura completa» o el porcentaje (redondeado hacia abajo, para
     que un periodo incompleto nunca diga 100 %), el número de huecos y su
     duración total.
   - Con huecos, el tiempo en rango dice que es «sobre las lecturas que hay, no
     sobre todo el periodo». No se bloquea por debajo de ninguna cobertura: no
     hay un mínimo aprobado y no se inventa (pregunta E2).
   - Sin lecturas: «Sin lecturas de Dexcom en …: no hay estadísticas», nunca
     `0 %` ni `None`.
   - Registro ilegible o recepción cerrada: la causa con su código, sin cifras.
4. **Periodos.** Botones «24 h» (por defecto, como `/stats`), «7 días» (168 h,
   el de la descripción de la herramienta), «14 días» y «30 días». Son
   constantes técnicas de consulta (`GlucoseStatsWindow`). No se ofrece un
   número de horas libre (pregunta E3). Cada botón lee de nuevo el registro de
   ese periodo, que termina en el instante del reloj inyectado.
5. **Pantalla.** «Estadísticas» (`native/stats`) en «Más», grupo «Aprendizaje y
   registro»: no hay otra entrada. Arriba los periodos y las cifras; debajo el
   formulario de límites. Sin avisos de política ni botones bloqueados
   (AGENTS.md §3, decisiones del 2026-11-28 y 2026-12-03). Cada entrada en la
   pantalla vuelve a leer las lecturas y los límites, para 24 h.
6. **Aislamiento.** El registro Dexcom se lee con `readDexcomScreen` en solo
   lectura (no crea el fichero). En instrumentación, `StatsRangeGuard` hace que
   ningún test lea ni cambie los límites guardados del móvil; las lecturas se
   inyectan con `MainActivity.glucoseStatsReader`.
7. Nada se sincroniza ni se envía a Legacy, Nightscout o Dexcom. `bolus_ai`
   conserva la autoridad de tratamiento y su `/stats` sigue funcionando.

## Diferencias con Legacy

| Legacy (`e48c4ab`) | Next | Motivo |
| --- | --- | --- |
| Límites 70, 180, 250 fijos | declarados por el usuario, sin defecto | literales sin procedencia (AGENTS.md §3) |
| Fuente Nightscout por red | registro local de Dexcom | local-first; Legacy no se necesita |
| Cuenta repetidas y conflictos | no las cuenta; dice cuántas quedan fuera | integridad de los datos (ADR 0020) |
| Sin cobertura | cobertura y huecos siempre a la vista | no presentar como completo lo que no lo es |
| Vacío: `Avg: None`, bajas `0` | «Sin lecturas …: no hay estadísticas» | ausente no es cero |
| Límite de entradas `horas × 12 + 60` | sin límite | no perder parte del periodo |
| Horas libres, `abc` → 24 h | 24 h, 7, 14 y 30 días | pregunta E3 |
| Solo media y TIR en la respuesta | todas las cifras de la herramienta | el caso de uso entero, sin el modelo de lenguaje |

Fórmulas y redondeos son iguales; los 23 vectores lo comprueban.

## Decisiones pendientes del propietario

- **E1.** «Por debajo» cuenta las lecturas por debajo del «desde» del rango
  (en Legacy, `< 70` y el rango `70–180` usan el mismo número). ¿Quieres
  (a) seguir así, (b) un límite propio para «bajas», como el de «muy altas», o
  (c) contar también «por encima del rango» con el «hasta»?
- **E2.** Con huecos, las cifras se calculan sobre las lecturas que hay y lo
  dicen. ¿Prefieres (a) seguir así, o (b) no dar tiempo en rango por debajo de
  una cobertura que tú fijes (por ejemplo, la de las guías de MCG que use tu
  endocrino)?
- **E3.** ¿Bastan 24 h, 7, 14 y 30 días, o quieres (a) poder escribir las horas
  como en `/stats 9`, o (b) añadir «la noche» (eso es el resumen matutino,
  `/morning`, todavía sin implementar)?

Hasta su respuesta: (a) en las tres.

## Plataforma iOS

La regla, los periodos y los límites como tipo son comunes. iOS necesitará su
lectura del registro y su almacenamiento de los tres límites.

## Pruebas

- **Vectores de Legacy.** `scripts/legacy-vectors/capture_glucose_stats_vectors.py`
  toma con `ast` el código exacto de `get_nightscout_stats`, `NightscoutStats`,
  `ToolError`, `tool_wrapper_stats` y la respuesta de `_exec_tool`, y lo ejecuta
  con un cliente de Nightscout sintético y el reloj fijo. Genera
  `GlucoseStatsLegacyVectors.kt` (23 casos de cifras, con ventana pedida y
  respuesta, y 9 de argumentos de `/stats`); `verify_legacy_vectors.py` lo
  reproduce.
- **Módulo** (`GlucoseStatisticsTest`): las cifras de los 23 vectores con los
  límites de Legacy como entrada de prueba; periodos; redondeo de Python con
  empates y casi empates; cifras sin límites; rango inclusivo; estructura de los
  límites; causa sin registro; sin lecturas no es cero; cobertura sin redondear
  al alza; repetidas, conflictos, fuera de intervalo y medidas antes de
  recibirse no cuentan.
- **JVM** (`GlucoseStatsScreenTest`): textos de todas las cifras, causa de cada
  límite ausente o inutilizable, cobertura y aviso de periodo incompleto, sin
  lecturas y registro ilegible, formulario sin valores iniciales y sus
  rechazos, modelo que lee el periodo elegido y guarda solo límites válidos;
  `PresentationTest` (la entrada de «Más»).
- **Dispositivo** (`GlucoseStatsDeviceTest`, añadida a `-e class` de
  `scripts/verify.ps1`; `NavigationDeviceTest` admite sus campos): cifras sin
  límites, guardar límites y verlos aplicados, rango invertido rechazado sin
  guardar, cada periodo lee lo suyo y la causa de un registro ilegible. **Escrita
  y compilada, no ejecutada** en esta entrega: queda para el propietario en el
  Pixel.
