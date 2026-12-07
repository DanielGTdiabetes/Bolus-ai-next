# ADR 0084: límites de Autosens alrededor de 1 y Bolo que se repinta solo

- Estado: **aceptado e implementado el 2026-12-06** (pruebas comunes y JVM; sin
  prueba de dispositivo nueva ni ejecutada en el Pixel)
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: Claude, lo técnico. **Sin decisión clínica nueva**:
  cierra dos puntos de «Observado y no cambiado» del ADR 0082
- Evidencia clínica requerida: ninguna. Las reglas siguen siendo candidatas
  (`usableForTreatment = false`)
- Fuente de Legacy: ninguna nueva. Los vectores capturados de Autosens
  (`HybridAutosensLegacyVectors.kt`, `DynamicIsfLegacyVectors.kt`,
  `LocalAutosensLegacyVectors.kt`, SHA `e48c4ab896751091f323379b17c6211aff793487`)
  no se han tocado y siguen pasando
- Modifica: ADR 0071 (límites de ratio), ADR 0072 §3 (coherencia de los ajustes
  de Autosens), ADR 0074 (Autosens en Bolo) y ADR 0082 («Observado y no
  cambiado»: «Autosens neutral fuera de los límites» y «Bolo no se repinta solo»)

## Contexto

El ADR 0082 dejó anotados dos defectos sin corregir:

1. **Autosens neutral fuera de los límites.** Ajustes → Cálculo dejaba guardar
   un máximo menor que 1 o un mínimo mayor que 1. Legacy solo rechaza
   `min_ratio <= 0`, `max_ratio <= 0` o `min_ratio > max_ratio`; con límites como
   1,05–1,2 el motor aplicaba siempre al menos ×1,05, y con hipo reciente o sin
   datos daba el ratio 1, fuera de los límites que el usuario había declarado.
2. **Bolo no se repintaba solo.** Un resultado en pantalla no se volvía a mirar
   hasta tocar algo: la antigüedad de la glucosa se quedaba congelada y un
   resultado calculado con una lectura de Dexcom o una glucosa escrita que ya
   había caducado seguía a la vista como vigente. Además, la dependencia de
   Dexcom se evaluaba con la frescura del momento de la lectura y no con la del
   instante del repintado.

## Decisión

### 1. Límites de Autosens: mínimo ≤ 1 ≤ máximo

**1 es el ratio neutro por definición**, no un valor clínico: Autosens divide el
ratio de hidratos y el ISF por su factor, y dividir por 1 los deja como están
(«sin ajuste»). Exigir que los límites lo contengan no introduce ningún valor ni
rango clínico nuevo; solo impide una configuración en la que «no ajustar» no es
una de las opciones permitidas.

- **Al guardar** (`shared/clinical-profile`, `AutosensSettings.problems`): con
  Autosens activado, un mínimo mayor que 1 o un máximo menor que 1 es
  `ProfileFailure.AUTOSENS_BOUNDS_EXCLUDE_ONE`
  (`profile.edit.autosens_bounds_exclude_one`), en el campo culpable.
  `ClinicalProfiles.save` lo rechaza y el formulario lo dice: «El mínimo no
  puede pasar de 1 ni el máximo bajar de 1: 1 es «sin ajuste» y debe quedar
  dentro de los límites». Va después de las causas existentes: un valor 0 o un
  mínimo mayor que el máximo conservan su causa. Con Autosens desactivado o sin
  elegir no se comprueba, como el resto. La ayuda de la tarjeta lo explica.
- **En el motor único** (`shared/bolus-engine`, `ratioBounds`): las tres reglas
  de Autosens (ISF dinámico por TDD, Autosens local e híbrido) rechazan esos
  límites con la causa estable **`autosens.ratio_bounds.exclude_neutral`**
  (`AutosensCauses.RATIO_BOUNDS_EXCLUDE_NEUTRAL`), igual que ya rechazaban los
  inválidos con `autosens.ratio_bounds.invalid`. El híbrido queda en
  `HybridAutosensState.ERROR` con ratio 1 (`AutosensCauses.NEUTRAL_RATIO`), es
  decir, **sin ajuste**: nada se recorta ni se corrige hacia un valor
  «razonable». La comprobación vive en el motor para que cualquier cliente
  (Android, iOS, réplica en sombra) la tenga, no solo la pantalla.
- **Límites ya guardados que no lo cumplen** (guardados antes de este ADR): el
  lector `AutosensSettings.read` los devuelve como están (`On`), a propósito,
  para que lleguen al motor y este los rechace con su código. Así Bolo dice
  «Autosens sin ajuste (×1): Los límites de Autosens no incluyen el 1 (sin
  ajuste): el mínimo debe ser como mucho 1 y el máximo al menos 1 (Ajustes →
  Cálculo).» y la auditoría guarda la causa. Si el lector los diera por
  desconocidos, Bolo calcularía sin Autosens y sin decir por qué.
- **Identidad**: las reglas pasan a `legacy-dynamic-isf-tdd-candidate-v2`,
  `legacy-autosens-local-candidate-v2` y `legacy-autosens-hybrid-candidate-v2`,
  porque su resultado cambia para esos límites. La versión del motor no cambia
  (`0.12.0-candidate`): forma parte de la huella de todo cálculo y cambiarla
  movería las huellas con Autosens desactivado, que deben seguir byte a byte.
  `legacyCombine`, la copia literal de Legacy que comprueban los vectores, no
  cambia.

### 2. Bolo se repinta solo

- **`ScreenTicker`** (`android/app/.../ui/BolusRefresh.kt`) llama a su acción
  cada `BolusRefresh.INTERVAL_MS` (30 s, el mismo intervalo técnico con el que
  Inicio y Basal releen la lectura; no es clínico) a través de un
  **`TickScheduler` inyectable**. En la app es `HandlerTickScheduler` sobre el
  hilo principal; en las pruebas, un planificador falso que avanza un reloj
  inyectado. Como mucho un tic pendiente; `stop()` lo cancela y un tic de una
  ejecución parada ni se dispara ni programa otro, aunque la propia acción pare o
  vuelva a arrancar el ticker.
- **Ciclo de vida** (`MainActivity`): arranca en `render()` cuando el destino es
  Bolo y la actividad está reanudada; se para en `render()` de cualquier otro
  destino, en `onPause` y en `onDestroy`. `tickBolus()` se puede disparar desde
  una prueba de dispositivo y se para solo si Bolo ya no está a la vista.
- **`BolusRefresh.tick()`** reutiliza la regla existente,
  `TestCalculationModel.invalidateIfChanged`, con las dependencias de Bolo en el
  instante del tic, construidas por la misma función que usa el repintado
  (`MainActivity.bolusDependencies`):
  - si el resultado ya no es vigente (lectura de Dexcom o glucosa escrita
    caducada, u otra entrada cambiada), se descarta y se **calcula otra vez**
    como ya hacía Bolo al cambiar una entrada (decisión del propietario del
    2026-12-05), se relee Dexcom y se repinta;
  - si no, se relee Dexcom y se repinta para que la antigüedad y la caducidad
    sean las del momento;
  - mientras un campo tiene el teclado, una antigüedad sola no repinta (se
    perdería el teclado); un resultado que ha dejado de ser vigente se quita
    igualmente. **Compromiso documentado**: seguridad antes que comodidad
    (AGENTS.md §1).
- **Dexcom en el instante**: `TestCalculation.dependencies(..., atEpochMs)` evalúa
  la lectura con `dexcomGlucose(dexcom, atEpochMs)`, igual que la petición del
  cálculo. Sin instante (llamadas antiguas) conserva la frescura de la lectura.
- **Nunca una lectura antigua sin su antigüedad**: la tarjeta «Glucosa» de Bolo
  dice ahora también la de Dexcom: «Dexcom · 190 mg/dL · hace 3 min» y, caducada,
  «Dexcom · caducada · hace 12 min», sin el número, como la tarjeta «Glucosa
  actual». Sin lectura dice «Dexcom» y la causa la da el bloque de Dexcom.
  La antigüedad la calcula `TestCalculation.dexcomGlucoseAge` (consumidor ya
  permitido de la presentación de Dexcom); `BolusLayout` y la pantalla solo
  reciben ese dato propio de Next. `verify.ps1` añade `BolusRefreshTest` a la
  lista de pruebas que usan lecturas presentadas sintéticas.

## Lo que no cambia

- Con Autosens desactivado o sin elegir, el bolo, su huella y su auditoría son
  los de antes byte a byte: no se lee nada de Autosens, la versión del motor no
  cambia y las pruebas `CandidateTemporaryModesTest` y
  `TemporaryModesIntegrationTest` («byte a byte») pasan sin recapturar.
- Los vectores capturados de Legacy no se han tocado.
- Sin valores clínicos nuevos ni por defecto; ausente no es cero; Next sigue sin
  autoridad de tratamiento ni escrituras en Dexcom o Nightscout.
- La validez de 10 minutos de la glucosa (ADR 0023 C5, ADR 0082) no cambia: el
  tic solo la vuelve a mirar.

## Pruebas

- `HybridAutosensTest`, `DynamicIsfTest`, `LocalAutosensTest` (comunes): límites
  1,05–1,2 y 0,7–0,95 dan `autosens.ratio_bounds.exclude_neutral`, el híbrido
  queda en `ERROR` con ratio 1 y el bolo lo recibe como 1; 1–1, 1–1,2 y 0,7–1
  calculan; los inválidos conservan su causa.
- `ProfileAutosensTest` (común): mínimo 1,05, máximo 0,95 y 1,2–1,2 rechazados
  en su campo; 1 en cualquiera de los lados vale; desactivado no se comprueba;
  `ClinicalProfiles.save` no guarda; el lector devuelve los ya guardados tal
  cual. La aserción antigua «1,2 y 1,2 son válidos» pasa a «1 y 1»: cambia la
  regla, no un vector capturado.
- `AutosensFormTest`: rechazo con su causa y texto en el formulario.
- `AutosensIntegrationTest`: ajustes guardados con 0,7–0,95 y 1,05–1,2 dan
  «Autosens sin ajuste (×1)» con la causa, el total sin Autosens (7,6 U) y nada
  recortado; cada causa nueva tiene su frase.
- `BolusRefreshTest` (nueva): el ticker y su parada sin callbacks pendientes;
  **resultado con Dexcom en pantalla, 10 minutos de reloj inyectado sin tocar
  nada y deja de ser vigente** (se calcula otra vez sin corrección y con el aviso
  de glucosa no comprobada); lo mismo con glucosa escrita; **la antigüedad
  mostrada cambia con el reloj sin interacción**; con el teclado solo repinta un
  resultado caducado; dependencias de Dexcom en el instante.

## iOS

La comprobación de límites está en `shared/clinical-profile` y en el motor
único, compartidos. El repintado es del adaptador de plataforma: un cliente iOS
repite el mismo tic (planificador inyectable, `invalidateIfChanged` y las mismas
dependencias en el instante) con el temporizador de su plataforma.

## Riesgos y pendientes

- Las clases de dispositivo que abren Bolo (`TestCalculationDeviceTest`,
  `AutosensDeviceTest` y otras) no se han ejecutado en el Pixel con este cambio:
  ahora Bolo se repinta cada 30 s mientras está a la vista.
- Si el usuario deja el teclado en un campo con un resultado a la vista y la
  glucosa caduca, el repintado le quita el teclado (compromiso de arriba).
