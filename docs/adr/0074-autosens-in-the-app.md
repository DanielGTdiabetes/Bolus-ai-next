# ADR 0074: Autosens en la app

- Estado: **aceptado e implementado el 2026-12-05** (pruebas JVM; las de
  dispositivo compiladas y sin ejecutar todavía; véase «Pruebas»)
- Fecha: 2026-12-05
- Fase y criterio de aceptación: la integración de LF-017 en la app. Con este
  ADR, LF-017 queda cubierta: «Comprobar ISF» (ADR 0059), reglas del motor
  (ADR 0071), ajustes (ADR 0072), sugerencias (ADR 0073) y su uso en Bolo,
  Análisis y tras una dosis (este ADR)
- Responsables de decisión: el propietario: «lo que quiero es que quede
  completo todo, nada de parcial» (2026-12-05). Los valores iniciales 0,7, 1,2
  y 180 min son los que él usa en `bolus_ai` (ADR 0072). Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. Las reglas son las candidatas
  del ADR 0071, con validación pendiente; los resultados llevan
  `usableForTreatment = false` y Next sigue sin autoridad de tratamiento
  (AGENTS.md §3 y §7). `bolus_ai` sigue siendo el único que escribe en Dexcom y
  Nightscout
- Amplía: ADR 0071, ADR 0072 y ADR 0073. Aplica el ajuste de sensibilidad del
  motor (`CandidateRequest.sensitivityAdjustment`, ADR 0071) en Bolo

## Contexto

El ADR 0071 portó al motor único el Autosens local, el ISF dinámico por dosis
diaria (TDD), su combinación híbrida y el asesor, sin que nada los llamara. El
ADR 0072 añadió el interruptor y los límites en Ajustes → Cálculo, y el
ADR 0073 la tienda de sugerencias de ISF con «Aceptar» y «Descartar». Faltaba
leer los registros del teléfono, aplicar el ratio en Bolo, explicarlo y
guardarlo con la dosis, dejar consultarlo en Análisis y disparar el asesor.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487`, copia local
con el push deshabilitado. Detalle en `LEGACY_SOURCE_MAP.md` §33 y §34.

1. **Bolo.** `bolus_calc_service.py::calculate_bolus_stateless_service`
   (~307-377) solo ejecuta Autosens con `user_settings.autosens.enabled`
   (`should_run_autosens`); una petición puede forzarlo con
   `enable_autosens` (línea ~200), que la web solo envía desde la
   «Sugerencia Autosens» de `ResultView.jsx`, a su vez sin efecto porque el
   backend nunca escribe «Autosens (Consejo)» (ADR 0071). Calcula el TDD, el
   local y el híbrido y pasa `autosens_ratio` y `autosens_reason` al núcleo,
   también cuando el ratio es 1,0.
2. **Presentación en el bolo.** `bolus_engine.py:154`: «🔍 Autosens:
   Ajustando ratios por X.XXx (motivo)» y las líneas «(Base …)» solo si
   `abs(ratio − 1) > 0.01`; `ResultView.jsx:350` muestra las líneas del
   `explain` que contienen «Autosens».
3. **Consulta.** «📡 Consultar Estado Actual (Live)» de
   `SettingsPage.jsx` (~1165-1182, solo con Autosens activado) y la tarjeta
   «Autosens (Sensibilidad)» de `StatusPage.jsx` (~73-90) llaman a
   `GET /api/autosens/calculate`, que devuelve el Autosens **local**, no el
   híbrido: «Ratio Actual: X.XXx» y su motivo.
4. **Disparo del asesor.** `check_autosens_advisor` es una función anidada en
   `api/bolus.py::save_treatment` (`POST /api/bolus/treatments`, líneas 181,
   291 y 393, `asyncio.create_task`), no en `/calc`. La llaman
   `useBolusCalculator.js:339` (guardar el bolo calculado) y
   `HomePage.jsx:496` (segunda parte de un bolo dividido). Sale si Autosens
   está desactivado, calcula el Autosens local de ese instante, evalúa el ISF
   de la franja de comida actual (`getattr(us.cf, slot, 30.0)`) y crea una
   `ParameterSuggestion`. Calcula
   `match_key = autosens_{slot}_{datetime.utcnow().date()}` pero no lo usa;
   el duplicado lo impide el índice único de pendientes.
5. **Basal real.** `dynamic_isf_service.py::_get_real_basal_doses`: la última
   fila por `effective_from` gana; los días de la basal van por
   `date.today()` y los de los bolos por `(now_utc − dt).days` (ADR 0071,
   diferencia 3).
6. **Pronóstico.** `api/forecast.py` (~583-609) calcula su propio Autosens
   local y divide ICR e ISF de la simulación.

## Decisión

### 1. Lo que lee Autosens, todo del teléfono

`application/AutosensInputs.kt`, puro y probado en JVM, construye las tres
peticiones del motor con lo que hay en el teléfono:

| Entrada | Next | Legacy |
| --- | --- | --- |
| Lecturas | las que muestra la gráfica de Dexcom, 24 h y 15 min, con su minuto en la zona del perfil | Nightscout |
| Tratamientos | registro de dosis y de comidas, como «Comprobar ISF» (ADR 0059), desde 32 h antes | tratamientos de Nightscout |
| Bolos del TDD | todas las dosis del registro de los últimos 7 días | `insulin or 0` de cada tratamiento |
| Basal real | registro de basal por fecha en la zona del perfil; de varias del mismo día, la suma (ADR 0082; antes, la anotada la última) | tabla `basal_dose` |
| Horario basal | `0` declarado: Next no guarda un horario en unidades (el recordatorio del ADR 0051 solo guarda la hora) | horario de los ajustes |
| Dosis diaria habitual | la de Ajustes; vacía es «ninguna» declarada y el motor usa la media de 7 días | `tdd_u` |
| Acción, ISF, ratio, absorción, límites | Ajustes → Cálculo; el ISF solo en mg/dL | ajustes |

**Excepción al ADR 0046.** El ADR 0046 impide que un caso de uso de cálculo
lea el registro de basal. El TDD de Legacy suma la basal real, así que
`AutosensInputs.kt` es el único archivo de `application/` que la lee, y solo con
Autosens activado (`AutosensInputs.dependencies`). La fórmula del bolo nunca ve
una entrada de basal: recibe solo el ratio híbrido. `scripts/verify.ps1` exime
ese archivo y nada más.

Nada se rellena: un registro sin leer, ilegible o sin empezar, la gráfica
cerrada, la zona o la unidad que faltan dejan esa entrada no disponible con su
causa, y el motor dice qué bloquea. Un registro más joven que su ventana
calcula con lo que tiene (ADR 0055).

### 2. Bolo

Con el interruptor activado (`AutosensProfile.On`), «Calcular» lee además el
registro de comidas, el de basal y la gráfica, calcula TDD, local e híbrido en
el mismo instante y pasa `hybrid.toSensitivityAdjustment()` a la petición,
como Legacy, también con ratio 1,0. Desactivado o sin elegir
(`Off`/`Unavailable`) no se lee nada más y la petición es
`SensitivityAdjustment.Off`: huella, texto canónico y registro de auditoría
idénticos a los de antes.

Bajo el resultado, en gris:

- ratio distinto de 1: «Autosens ×0,70 · {motivo de Legacy}» y «Ratio 10 →
  14,29 g/U · ISF 50 → 71,43 mg/dL/U» con los hechos del motor;
- ratio 1: una línea «Autosens sin ajuste (×1): {causa real}» (hipo en las
  últimas 12 horas, registro o gráfica ilegible, pocos datos, sin TDD…).

El aviso del motor `autosens.ratio_applied` queda en la auditoría y no se
repite en la lista de avisos.

### 3. Auditoría

`CalculationAudit` escribe el bloque `autosens.*` y pasa a
`calculation-audit-result/v4` solo cuando el cálculo llevó Autosens: ratio y
motivo usados, estado, referencia (huella del híbrido), ajustes (mínimo,
máximo, absorción, dosis habitual), identidad del híbrido, del local y del
TDD con sus huellas, sus causas o su desglose (lecturas, tratamientos,
desviaciones, TDD reciente, media, referencia, origen de la basal, motivo de
seguridad). Un cálculo sin Autosens sigue en v3, byte a byte. El registro
rechaza (`calculation_audit.autosens_does_not_match_request`) un bloque que no
sea el ajuste que llevó la petición o que sea de otro instante.

### 4. Cuándo se recalcula

Con Autosens activado, el resultado depende también del registro de comidas y
del de basal (`AutosensDependencies`); el de dosis ya estaba. Si cambian, Bolo
recalcula como con una dosis nueva (decisión del propietario del 2026-12-05).
Las lecturas no entran: como la glucosa del formulario, una lectura nueva solo
recalcula cuando Bolo toma la glucosa de Dexcom, no cada cinco minutos.

### 5. Ajustes → Análisis

Tarjeta «Autosens» al final, con «Calcular ahora»: «Calculado a las HH:mm»,
«Combinado: …», «Sensibilidad (24 h): …», lecturas y desviaciones válidas,
«Dosis diaria (TDD): …», últimas 24 h, media de 7 días, referencia y origen de
la basal, y el motivo de seguridad si lo hay. Desactivado: «Autosens está
desactivado en Ajustes → Cálculo.»; sin elegir: «Autosens está sin elegir en
Ajustes → Cálculo.». Solo muestra: no guarda ni aplica nada.

### 6. Asesor

Como en Legacy, tras guardar un bolo: después de anotar una dosis rápida desde
Bolo o la segunda parte de un dual, y solo con Autosens activado, se calcula el
Autosens local de ese instante y `AutosensAdvisorTrigger` evalúa el ISF del
tramo del perfil de ese minuto. Fuera del ruido, guarda una sugerencia
pendiente (`IsfSuggestionActions.add`, origen `autosens_advisor`) con
identificador `autosens-{desde}-{hasta}-{fecha local}`: una por tramo y día,
también si ya se aceptó o descartó, y nunca si hay otra pendiente que se
solape. El aviso local se pide solo si se insertó. Corre después de guardar y
repintar; su resultado va solo al registro técnico (fuente `autosens_advisor`,
códigos `autosens_advisor.suggested`, `.already_today`, `.pending_exists`,
`.run_failed` o la causa del motor), nunca como un problema de la dosis. Nada
cambia los ajustes sin «Aceptar» (ADR 0073).

### 7. Copia local

`isf-suggestions.db` entra en la copia local (ADR 0070): la fusión del ADR 0073
con la copia la había dejado fuera.

### 8. Estado

No se añade una línea a «Estado» (ADR 0065): sus grupos son fuentes, avisos,
almacenes y app, y un interruptor clínico no tiene sitio natural allí. La
consulta es la tarjeta de Análisis.

## Diferencias con Legacy

| Punto | Legacy | Next |
| --- | --- | --- |
| Disparo del asesor | en `save_treatment`, con cualquier tratamiento guardado por la web | tras anotar una dosis rápida desde Bolo o la segunda dosis de un dual |
| ISF del asesor | franja de comida, relleno 30,0 | tramo del perfil del minuto; sin valor, causa |
| Un aviso por día | `match_key` calculado y sin uso; solo el índice de pendientes | identificador por tramo y fecha local: no se repite aunque se haya descartado |
| Fecha | `utcnow().date()`; basal por `date.today()` | fecha en la zona del perfil para la basal y el asesor |
| Consulta | Autosens local | híbrido, local y TDD |
| Horario basal | de los ajustes | `0` declarado |
| Línea del bolo | solo si `abs(r − 1) > 0,01` | siempre, con la causa si es 1 |

## No portado

- El Autosens propio del pronóstico (`api/forecast.py`): Next no reproduce la
  simulación de glucosa de Legacy (ADR 0068, decisión 8 del plan).
- `enable_autosens` por petición y la «Sugerencia Autosens» de
  `ResultView.jsx`: sin efecto en Legacy (busca «Autosens (Consejo)», que nadie
  escribe).
- `GET /api/autosens/runs` y el historial de ejecuciones: sin llamador.
- El filtro de compresión de Nightscout (apagado por defecto): las lecturas de
  Next son las del receptor local.
- El mensaje de Telegram `send_autosens_alert`: lo sustituye el aviso local del
  ADR 0073, sin el texto de validación.

## Estrategia iOS

Reglas, vectores y la construcción de peticiones (`AutosensInputs`) son lógica
sin plataforma. iOS leerá sus propios registros y gráfica y llamará al mismo
motor; la tarjeta, el disparo tras la dosis y el aviso son de plataforma.

## Pruebas

- **JVM** (`AutosensIntegrationTest`, 11 pruebas): desactivado o sin elegir no
  cambia petición, huella ni auditoría v3; activado calcula 5,3 U frente a
  7,6 U con ×0,70 y sus líneas; hipo reciente neutraliza; gráfica, dosis o
  basal ilegibles dan su causa; ventanas, zona y basal por día; comidas y basal
  como dependencias; asesor (inserta y avisa una vez, mismo día, ruido, cambio
  pequeño, ISF sin valor, mmol/L, pendiente que solapa, almacén ilegible);
  textos de Análisis; auditoría v4 y su paso por el registro de dosis; frase
  propia para cada causa nueva. `LocalBackupStoresTest` y
  `BackupRegistryCoverageTest` con la tienda de sugerencias. Suite JVM de la
  app: 469 pruebas, 0 fallos.
- **Dispositivo**, compiladas y sin ejecutar: `AutosensDeviceTest` (3 pruebas,
  añadida a `-e class` de `scripts/verify.ps1`): Bolo con ×0,70, sus líneas y
  la auditoría v4 de la dosis anotada, sin sugerencia; desactivado igual que
  antes; tarjeta de Análisis. Siguen pendientes de ejecutar las de los
  ADR 0072 y 0073: `ClinicalProfileAutosensDeviceTest`,
  `SqliteIsfSuggestionStoreDeviceTest` e `IsfCheckDeviceTest`, y
  `LocalBackupDeviceTest` por la tienda añadida a la copia.

## Riesgos

- El ratio cambia la dosis calculada de Bolo cuando el propietario activa
  Autosens. Mitigación: apagado salvo que él lo active, la línea dice el ratio
  y por qué, la auditoría lo guarda entero y Next no tiene autoridad de
  tratamiento.
- Sin horario basal en unidades y sin dosis habitual, el TDD sale solo de los
  bolos más la basal anotada; con un registro de basal incompleto puede diferir
  de `bolus_ai`. Se ve en la tarjeta («basal: …»).
- La fecha en la zona del perfil difiere de la mezcla UTC/local de Legacy cerca
  de medianoche.
- El asesor de Next no vuelve a proponer el mismo tramo el mismo día tras un
  «Descartar»; Legacy podría hacerlo.
