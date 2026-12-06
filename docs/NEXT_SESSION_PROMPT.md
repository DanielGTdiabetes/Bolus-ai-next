Trabaja en E:\projects\Bolus-ai-next y continúa desde origin/main actualizado.

ESTADO EN MAIN — 2026-10-12
Existen y están integrados: recepción Dexcom por permiso con presentación en
Inicio y Bolo (ADR 0023), motor candidato único `0.3.0-candidate` con cálculo de
prueba en Bolo y paridad exacta en 12 vectores de Legacy `bcac891` (ADR 0024) y
límites del cálculo en el perfil versionado (ADR 0025). Ningún resultado es
utilizable para tratamiento. La recepción real offline ya pasó en el Pixel antes
y después de reiniciar. I-3 demostró que hace falta `QUERY_ALL_PACKAGES`, ya
añadido; Diagnóstico muestra la puerta abierta y los cuatro titulares aprobados.
`scripts/verify.ps1 -DeviceTests` pasó: 176 pruebas instrumentadas y 374 unitarias,
incluidos los límites de perfil de PR #58. Wi-Fi y datos quedaron restaurados.
Estado de pruebas y límites de la evidencia en
docs/validation/pixel-dexcom-and-calculation-2026-10-12.md; prevalece sobre los
pendientes históricos de las dos validaciones anteriores.

ENTREGA 2026-10-12 — LÍMITES DEL CÁLCULO EN EL PERFIL (ADR 0025)
Paso de redondeo, bolo máximo y corrección máxima son límites del perfil en el
esquema de contenido 2. Se introducen una vez en Ajustes → Cálculo, se versionan,
se confirman con la versión y el cálculo de prueba los toma de ella. Ya no se
teclean en Bolo. `clinical-profile.db` v3 (`profile_limits`) migra desde v1 y v2
sin rellenar nada. Las versiones de esquema 1 los dejan desconocidos
(`profile.<código>.not_in_schema`) y bloquean solo B2, D y E. Evidencia y
comprobaciones P1, P6 y P7 del Pixel en docs/validation/profile-limits-2026-10-12.md.

PR #60 INTEGRADA EN `01c51de` — IOB CANDIDATO EN EL MOTOR (ADR 0026)
`org.bolusai.engine.iob.CandidateIob` calcula el IOB desde un historial de dosis
explícito con las curvas de Legacy `bcac891` y el bolo extendido. Paridad exacta
en 19 vectores capturados con scripts/legacy-vectors/capture_iob_vectors.py.
Sin defaults de DIA, curva ni pico. El historial declara su cobertura y debe
llegar desde `ahora - max(DIA, duración efectiva) - extendido máximo`; si no, bloquea. Solo una lista
vacía con cobertura suficiente da `0 U`. Aún no tiene productor: Bolo sigue con
IOB manual. Paridad de Walsh en iOS sin comprobar (exp de la plataforma).
La ventana usa la duración efectiva de las tablas sin estirar (regresión del
falso cero con DIA 4,99 h). verify.ps1 y la CI reproducen los vectores de Legacy.

PR #60 INTEGRADA EN `01c51de` — ACCIÓN DE LA INSULINA EN EL PERFIL (ADR 0027)
DIA (h), curva y pico (min enteros) en el esquema de contenido 3, sin defaults
ni rangos. `clinical-profile.db` v4 migra desde v1 a v3 sin rellenar nada. Las
versiones anteriores la dejan desconocida. Aún no se traduce a `InsulinAction`.
A1–A3 pasaron en el Pixel: `verify.ps1 -DeviceTests`, 401 pruebas JVM y 181
instrumentadas, sin fallos, tras corregir dos pruebas en `ff6c2f0`.
La base real era v2 vacía, no un perfil v3 confirmado: copia verificada y
actualización v2 → v4 correctas, sin relleno ni cambios de filas. A4 queda no comprobada (no había perfil real v3) por decisión del propietario, que autorizó integrar la PR de prueba. Receptor de Next restaurado a habilitado y
permiso conservado; Legacy y Dexcom sin cambios. Evidencia y límites en
docs/validation/profile-insulin-action-2026-10-12.md. El propietario autorizó
integrar la PR #60 de prueba el 2026-10-12; no habilita uso terapéutico.

CONTINUACIÓN — IOB CON HISTORIAL SINTÉTICO (2026-11-22)
El propietario eligió historial sintético para esta prueba. `TestCalculationTest`
ejercita el recorrido en JVM desde el perfil confirmado y la cobertura de dosis
hasta el IOB candidato y el total de prueba. Ver ADR 0026, «Prueba con historial
sintético». Bolo conserva el IOB manual. Antes de conectarlo al historial real,
queda elegir su origen y llevar al cálculo la procedencia y huella del IOB.

ENTREGA 2026-11-28 — HISTORIAL LOCAL DE DOSIS E IOB CALCULADO EN BOLO (ADR 0028)
Decisión del propietario: el historial de dosis es local y lo alimenta Bolo,
como en `bolus_ai`; Next debe funcionar entero en el móvil. `shared/insulin-history`
(inicio del registro, dosis y anulación, append-only e idempotente),
`insulin-doses.db` v1 y elección en Bolo entre IOB a mano e IOB calculado. El IOB
calculado lleva su huella a la del bolo. Registro sin empezar, ilegible o sin
cubrir toda la acción de la insulina bloquea; nunca es 0. Entradas sin autoridad
de tratamiento y sin sincronización. `main` de Legacy era `e48c4ab` ese día; las
reglas siguen fijadas en `bcac891` y la diferencia no está auditada.
Las pruebas que quieran un registro en dispositivo inyectan
`MainActivity.doseLedgerFactory`; sin ella el registro es no disponible.
Una dosis registrada desde un cálculo guarda en su fila el registro de auditoría
(petición canónica y resultado). `verify.ps1 -DeviceTests`: 189 instrumentadas OK
en el Pixel. En ese Pixel el receptor Dexcom de Next está habilitado para la
recepción real: antes de las pruebas `pm default-state` y después `pm enable`,
ambos con `run-as org.bolusai.next` (docs/validation/local-dose-ledger-2026-11-28.md).
Pendiente: recorrido manual del registro en Bolo y prueba instrumentada de sus
diálogos.

ENTREGA 2026-11-28 — FIBRA Y WARSAW EN EL CÁLCULO (ADR 0029)
Reglas de Legacy `bcac891` en el motor único (`0.5.0-candidate`, conjunto v2,
códec de petición v3), paridad exacta en 23 vectores nuevos
(`capture_nutrition_vectors.py`). Perfil con esquema de contenido 4: cinco
campos (`fiber_factor`, `fiber_threshold`, `warsaw_factor_simple`,
`warsaw_factor_dual`, `warsaw_trigger`), sin defaults; factor `0` = regla
desactivada. Sin migración de base: usan `profile_limits`. Fibra, grasa y
proteína son entradas explícitas; vacío bloquea la comida. La comida manual de
Bolo pide los tres. La parte extendida de Warsaw se redondea aparte y se suma
al total; la entrega dual sigue sin aplicarse. `main` de Legacy (`e48c4ab`) no
cambia el cálculo respecto de `bcac891`.

MYFITNESSPAL — DECISIÓN DEL PROPIETARIO 2026-11-28
Health Connect descartado (retraso y fallos). Hacer el enlace por sesión de
MyFitnessPal (cookies), como Hermes en Legacy, pero en el propio móvil y sin
servidor. El BMAX ya no existe: lo sustituye el EVO-X2.
Auditoría y diseño en docs/adr/0032-myfitnesspal-session-on-device.md, en estado
propuesto. Condición del propietario: no puede crear conflicto con `bolus_ai`
(sesión propia en el móvil, solo lectura, nada hacia Legacy, solo a petición,
interruptor apagado por defecto). El adaptador del mini PC ya está auditado
(sección «Adaptador del mini PC» del ADR): usa la librería pública
`myfitnesspal` 2.1.2 y lee la página `https://www.myfitnesspal.com/food/diary?date=`
con la sesión; no hay interfaz privada. El EVO-X2 es accesible por SSH con el
alias `evo-x2` y clave; solo lectura, sin abrir su `.env`.

ENTREGA 2026-11-28 — MÓDULO `shared/mfp-import` (ADR 0032, PRIMERA ENTREGA)
Paquete `org.bolusai.mfp`, común, sin dependencias, sin red y sin sesión; nada
lo usa todavía y `verify.ps1` lo exige. `MfpDiaryPage` es el texto de la página
sin interpretar; `MfpDiaryInterpreter` da comidas con totales exactos en
milésimas o fallos `mfp.page.*`; `ReadStableMfpDiary` lee con los puertos
`MfpDiaryReader` y `MfpPause` hasta dos cargas iguales (máximo tres, pausa de
4 s observada en Legacy) y devuelve las comidas estables y las que cambiaron.
El SHA-256 llega por el puerto `MfpSha256`. Ilegible, negativo o columna no
configurada es desconocido, nunca `0`; un total es desconocido si lo es algún
alimento. Una coma que no sea separador de miles deja el valor desconocido, y
la dirección final debe llevar `date=` con el día pedido. 28 pruebas con datos
sintéticos. Detalle en «Primera entrega implementada» del ADR 0032.

ENTREGA 2026-11-28 — ENLACE ANDROID DE MYFITNESSPAL (ADR 0032, SEGUNDA ENTREGA)
Menú → Ajustes del móvil, bloque MyFitnessPal. Interruptor apagado por defecto
(`MfpLinkSwitch`). `MfpWebSession` es la única clase que abre conexiones: un
`WebView` con la sesión del usuario, cada petición comprobada con `MfpHosts`
(página en `www.myfitnesspal.com`, recursos en `myfitnesspal.com` y subdominios,
solo HTTPS; lo demás se bloquea y se lista). `MfpExtraction` lee la tabla con un
guion fijo de solo lectura. `ImportMfpMeal` crea o revisa el borrador
`mfp:<fecha>:<comida>`; la línea `mfp-revision=` de las notas dice qué revisión
está importada; desconocido queda sin dato. Sin tabla ni base nuevas.
`verify.ps1` admite solo `INTERNET` y `QUERY_ALL_PACKAGES`, y limita red,
direcciones y consumidores del módulo. Probado en JVM y en el Pixel con una
página sintética: `verify.ps1 -DeviceTests`, `OK (198 tests)`, con
`MfpWebSessionDeviceTest` y `MfpLinkDeviceTest`
(docs/validation/mfp-link-device-2026-11-28.md). Nada se ha probado contra
MyFitnessPal. Android 17 añade solo `ACCESS_LOCAL_NETWORK` a la app; Next no lo
declara.
VALIDADO CON LA SESIÓN REAL el 2026-11-28
(docs/validation/mfp-link-real-session-2026-11-28.md): el inicio de sesión
necesita `challenges.cloudflare.com` (admitido solo como recurso); para el día
de hoy MyFitnessPal quita `date=` de la dirección y el día se confirma con
`input#date_selector` (`MfpDiaryPage.declaredDates`); totales reales correctos;
importación sin duplicar (nueva, misma versión y revisión nueva, las tres con
datos reales); Hermes siguió leyendo con su sesión. El diario no tenía columna
de fibra y el propietario la añadió ese día desde la web (sodio por fibra, sin
versión de pago): desde entonces Next la importa y Hermes envía a `bolus_ai`
la fibra real en lugar de `0`. Sin esa columna Next deja la fibra sin dato y
Bolo la pide; desde el 2026-11-29 no es una decisión pendiente («la fibra ya la
leíamos de MyFitnessPal», propietario). No volver a plantearla. La
página llega en inglés a Next y a Hermes aunque la web del propietario esté en
español; Next solo reconoce columnas en inglés y una cabecera sin ninguna
columna conocida da `mfp.page.columns_not_recognized` (no se importa nada).
LÍMITE DE RED IMPUESTO POR EL SISTEMA (ADR 0032, sección del mismo nombre;
docs/validation/mfp-network-boundary-2026-11-28.md). Comprobado en el Pixel
(WebView 158.0.8127.46): el `WebView` sigue la redirección de un recurso sin
volver a llamar a `shouldInterceptRequest`, así que el filtro de `MfpHosts` no
ve ese destino (el riesgo era real); la redirección de la página mostrada sí
pasa por `shouldOverrideUrlLoading`. Por eso la app declara
`res/xml/network_security_config.xml`: por defecto no confía en ninguna
autoridad de certificación y solo `myfitnesspal.com` con subdominios y
`challenges.cloudflare.com` confían en las del sistema, sin tráfico en claro.
Hacia otro host no sale ninguna petición HTTP (sí DNS, TCP y el saludo TLS con
el nombre del host). `localhost` queda fuera: Android le da su propia
configuración. `verify.ps1` exige el atributo, la forma exacta del recurso con
los hosts leídos de `MfpHosts.kt`, que no haya otra copia y que producción no
trate errores de certificado; `MfpNetworkSecurityConfigTest` (JVM) exige la
equivalencia con `MfpHosts`. Añadir un host exige cambiar los dos a la vez.
`MfpNetworkBoundaryDeviceTest` está en la lista de `verify.ps1`;
`MfpNetworkBoundaryProbe` usa Internet, no está en la lista y solo corre con
`-e mfpNetworkProbe true`. Vigilar unos días que `bolus_ai` sigue importando.
PASOS ANTERIORES, todos hechos (ADR 0032, «Pendiente con el
Pixel y el propietario» y «Página real saneada»): inicio de sesión real y
lectura de un día, anotando los hosts bloqueados; página real saneada como
fixture (cabeceras y separador de miles de `/es/`); y prueba controlada de que
Hermes sigue leyendo tras la segunda sesión. Las pruebas que lancen
`MainActivity` reciben un interruptor apagado que no se guarda; para encender
el enlace inyectan `MainActivity.mfpSwitchFactory` y `MainActivity.mfpAnswers`.
El equivalente del disparo automático al cerrar MyFitnessPal y del aviso de
revisión está en el ADR 0035 (bloque de 2026-11-29).

ENTREGA 2026-11-29 — LEER MYFITNESSPAL AL SALIR Y AVISO DE REVISIÓN (ADR 0035)
Equivalente del disparo del Companion y del mensaje de Telegram de Legacy
(`e48c4ab8`, fuentes en LEGACY_SOURCE_MAP §10). Segundo interruptor del bloque
MyFitnessPal, apagado por defecto y que no sobrevive al enlace
(`MfpLinkSwitch.readOnExit`). `MfpExitWatchService`: servicio de accesibilidad
con solo `typeWindowStateChanged` y `canRetrieveWindowContent="false"`; lo
activa el usuario en los ajustes del sistema. `MfpExitTracker` (puro): salida =
MyFitnessPal delante, luego una ACTIVIDAD de otro paquete, 6 s sin volver y
30 s de enfriamiento (tiempos de Legacy). Lee el día actual con `MfpWebSession`
sin vista, `ReadStableMfpDiary` e `ImportMfpMeal` (`ReadMfpOnExit`), y
`MfpReviewNotifier` lanza una notificación por comida guardada que abre su
borrador en Comidas (`MainActivity.openFromNotice`, `MealDraftModel.openDraft`).
Permiso nuevo: `POST_NOTIFICATIONS`. La pantalla muestra el estado del
servicio, de los avisos y la última lectura al salir. `verify.ps1` fija el
servicio, su configuración, los tres permisos y los interruptores.
VALIDADO EN EL PIXEL el 2026-11-29 (docs/validation/mfp-read-on-exit-2026-11-29.md):
`verify.ps1 -DeviceTests`, `OK (214 tests)`, y recorrido real con el
propietario: salida detectada, lectura en segundo plano unos 12 s después,
borrador y aviso que abre Next. En su Pixel quedaron encendidos el interruptor,
el servicio y los avisos. Con
el interruptor encendido y `bolus_ai` en marcha hay dos lecturas seguidas de la
cuenta (Hermes y Next).

CIERRE DE LA FASE 8 — 2026-11-29 (docs/validation/mfp-phase8-closure-2026-11-29.md)
LF-011 y la fase 8 quedan CUBIERTAS. Hecho ese día con el propietario:
- Página real saneada: `scripts/mfp/diary-structure.js` (solo estructura: cifras
  como `9`, letras de los alimentos como `a`, atributos sin valor) evaluado una
  vez en el diario cargado en la sesión de Next, por el canal de depuración del
  `WebView` (`scripts/mfp/read-diary-structure.mjs`; pide permiso al propietario
  cada vez). Fixture `android/app/src/androidTest/assets/mfp/diary-real-structure-2026-11-29.html`
  y respuesta del guion de extracción en `android/app/src/test/resources/mfp/`;
  pruebas `MfpRealStructureTest` (JVM) y `MfpWebSessionDeviceTest`. El
  analizador no necesitó cambios. Solo la primera `tr.meal_header` trae columnas.
- `/es/`: columnas y comidas traducidas y PUNTO como separador de miles. No se
  lee (`mfp.page.columns_not_recognized`). No añadir traducciones de columnas
  sin tratar antes el formato numérico.
- Teclado y cortina dentro de MyFitnessPal no disparan lectura. Hermes importó
  en `bolus_ai` a la vez que Next leía (`posted=1`, `failures=0`). Lectura
  fallida sin red: aviso `mfp.read.transport_failed`, retirado por la siguiente
  lectura correcta. Sin probar: sesión rechazada real y convivencia de días.
- SERVICIO CAÍDO: tras `verify.ps1 -DeviceTests` (la instrumentación detiene la
  app) Android deja el servicio de accesibilidad activado pero sin enlazar
  (`dumpsys accessibility`: en `Crashed services`, `Bound services` vacío) y
  «Leer al salir» deja de funcionar. La pantalla ahora lo dice
  (`mfp.exit.watch_not_running`, `MfpExitWatchService.connected`).
  `verify.ps1 -DeviceTests` llama al terminar a
  `scripts/RestoreExitWatchService.ps1`, que lo apaga y enciende por `adb` solo
  si el usuario lo tenía activado y Android lo lista como caído (permiso del
  propietario del 2026-11-29). Comprobado en el Pixel. Si el script avisa de
  que sigue sin estar en marcha, pedir al propietario que lo apague y encienda
  en Ajustes → Accesibilidad. Rehabilitar el receptor Dexcom (`pm enable`)
  reinicia la app pero el sistema reenlaza el servicio solo.

BLOQUEO DURABLE DE DEXCOM LEVANTADO — 2026-11-28
Next no registraba lecturas en el Pixel desde el 2026-11-15: bloqueo durable
`producer_version_changed` tras un cambio de versión de Dexcom ese día (luego
reinstalada en 4537, mismo firmante, otro binario). El propietario decidió
levantarlo: política `adr0023-i2b-2026-11-28`, mismas anclas y conjunto.
Gluroo solicita el permiso Dexcom sin tenerlo: si lo obtiene, o si Dexcom
cambia de versión, vuelve el bloqueo y hace falta decisión nueva. Pendiente:
que Diagnóstico muestre el bloqueo guardado (`gate_now` no lo consulta).
Ver docs/validation/dexcom-durable-block-2026-11-28.md.

GLUCOSA ACTUAL DESDE DEXCOM — DECISIONES DEL PROPIETARIO 2026-11-28
B1 aprobada: la hora que envía Dexcom es la hora de medida (segundos UTC).
Vigencia aprobada: una lectura es «Glucosa actual» hasta 10 minutos después de
su medida; más antigua, caducada y no se usa. No volver a preguntarlo.
Implementado en `LatestReadingPresentation.kt` (selección por hora de medida
dentro del último mensaje, `future_timestamp`, `ReadingFreshness`), en la
tarjeta «Glucosa actual» de Inicio y Bolo y en el cálculo de prueba, que
comprueba la vigencia en su propio instante. Inicio relee cada 30 s. Las
menciones anteriores a «hora de medida no verificada», «vigencia sin política»
y «B1 sin aprobar» de este documento son historia. Pendiente: que Ajustes →
Glucosa muestre la lectura. Detalle en la sección del ADR 0023 de esa fecha.

PANEL TÉCNICO DE DEXCOM SOLO EN DIAGNÓSTICO — 2026-11-28
Por decisión del propietario, Inicio y Bolo muestran la lectura una sola vez,
en «Glucosa actual». El panel «Última lectura Dexcom recibida» ya no está en
ellas; su estado, sin número, va en Diagnóstico (ADR 0023, sección de esa
fecha). El resumen de Inicio ya no es fijo: véase «ENTREGA 2026-12-03» más
abajo. Sigue sin haber regla de COB en Next.

GRÁFICA DE LECTURAS REALES EN INICIO — 2026-11-28
Inicio muestra bajo «Glucosa actual» un punto por lectura real de Dexcom de las
últimas 3 h (hora de medida, mg/dL). Sin línea, interpolación, tendencia,
rango objetivo ni predicción; los tramos sin lectura se nombran. Caso de uso
`PresentGlucoseChart` (shared/dexcom-g7-payload), lectura `window()` del
registro, composición `GlucoseChartBlock`. La selección de «Glucosa actual»
busca ya la mayor hora de medida en todo el registro (`latest()`), no solo en
el último mensaje. La gráfica de PREDICCIÓN que sugirió el propietario NO
está: Next no tiene motor de predicción. La auditoría de LF-015 con SHA y sus
vectores ya están hechos (bloque «AUDITORÍA DEL PRONÓSTICO DE LEGACY» más
abajo); lo siguiente son las decisiones del propietario del §14 del informe.

ESCRITURA EN DEXCOM — AVISO DEL PROPIETARIO 2026-11-28
Legacy escribe en el historial de la app Dexcom todos los bolos y la insulina
basal (también hidratos, ejercicio y notas): el Companion envía broadcasts a
`com.dexcom.g7` (`DexcomEventWriter.kt`, inventario LF-031). Cuando Next asuma
esta función debe haber relevo explícito: nunca Legacy y Next emitiendo a la
vez, o Dexcom tendrá entradas duplicadas. Lo mismo vale para Nightscout.
ACTUALIZACIÓN 2026-12-06 (ADR 0092): el propietario autoriza el relevo. Next
escribe en Dexcom (rápida, lenta, hidratos) y en Nightscout (tratamientos y
glucosa) con interruptores apagados por defecto en Ajustes → Dexcom y
Ajustes → Nightscout; solo lo anotado desde su encendido, lo anterior a mano.
Pendiente: que el propietario pare `bolus_ai` y la comprobación en el Pixel
(«Comprobación en el móvil» del ADR).

ENTREGA 2026-11-28 — REDUCCIÓN POR EJERCICIO (ADR 0031)
Tabla de Legacy `bcac891` (baja 0,15/0,30; moderada 0,30/0,55; alta 0,45/0,75 a
60 y 120 min) en el motor `0.6.0-candidate`, conjunto v3, códec v4, con 23
vectores (`capture_exercise_vectors.py`). Paso `exercise` entre IOB y redondeo.
Bolo: sin ejercicio o previsto con minutos enteros e intensidad; datos
desconocidos bloquean. La sombra lee minutos e intensidad del desglose. Los 325
cálculos reales de Legacy coinciden con Next.

AUDITORÍA DEL PRONÓSTICO DE LEGACY (LF-015) — 2026-11-28
Solo lectura, Legacy `e48c4ab8`: docs/audit/legacy-forecast-2026-11-28-e48c4ab8.md
y §9 de docs/LEGACY_SOURCE_MAP.md. El pronóstico de Legacy es un simulador
propio por pasos (bolos, hidratos, basal, tendencia) con decenas de literales
sin procedencia y variantes que no coinciden; no recibe IOB ni COB y no entra
en ninguna dosis. 101 vectores observados del motor en
docs/audit/vectors/legacy-forecast-vectors.json
(`capture_forecast_vectors.py`, reproducidos por verify), sin consumidor: Next
NO tiene motor de predicción y no se implementa nada hasta que el propietario
decida lo del §14 del informe (modelo aceptado, ajustes uno a uno, curva de
absorción, regla de COB, registro de comidas con hora, incertidumbre, cuándo no
se dibuja). No portar literales de esa auditoría por semejanza.

REVISIÓN CRÍTICA DEL PRONÓSTICO (LF-015) — 2026-12-03
Solo lectura, Legacy `e48c4ab8` (main sin cambios desde la auditoría):
docs/audit/legacy-forecast-review-2026-12-03-e48c4ab8.md. Explica con números
dónde la curva de bolus_ai engaña (bolo exacto que predice hipo según la curva
de insulina, bolo dividido contado dos o tres veces desde la nota, amortiguación
«anti-pánico» por comidas ya terminadas, multiplicador de sensibilidad doble,
hidratos inventados, recorte a 20/600, glucosa antigua) y termina en una hoja de
11 decisiones con la recomendación del agente (núcleo solo, sin parches; curva
de hidratos elegida midiendo). Casos sintéticos reproducibles con
`scripts/legacy-vectors/forecast_review_cases.py`.
MEDICIÓN REAL (autorizada el 2026-12-03, §7 de la revisión): 19 días, solo
agregados calculados dentro de la base del NAS (`scripts/shadow/forecast_backtest.sql`).
Ni el pronóstico de Legacy ni el «núcleo» (glucosa − insulina + hidratos)
superan a «la glucosa se queda igual» en ningún horizonte (2 h: 43 y 41 frente
a 23 mg/dL de error medio); con comidas anuncian hipos que no ocurren. Por eso
la recomendación cambió: NO dibujar una línea de fórmula. Plan desde cero en
docs/FORECAST_CHART_PLAN.md: fase 1 carril de IOB/COB futuros y marcas de
eventos (sin decisiones clínicas nuevas), fase 2 banco de medida en Next, fase 3
banda con percentiles del cambio real del propietario, fase 4 fórmulas solo como
candidatas. Pendiente del propietario: las 8 decisiones del §5 del plan. NO hay
motor de pronóstico en Next.
FASE 1 HECHA (2026-12-04, ADR 0040): el propietario pidió la gráfica nueva
(decisiones 1 y 2 aceptadas). `engine.forecast.CandidateActivityLane` lleva el
IOB y el COB candidatos hacia delante hasta cero; Inicio y Predicción muestran
«Lo que queda por actuar» y marcas de dosis y comidas. Siguen pendientes las
decisiones 3 a 8 (banda, casos mínimos, siembra desde bolus_ai, criterio de
fórmula, paridad) para las fases 2 a 5.
MEDICIÓN DE DOS CANDIDATOS MÁS (2026-12-05, autorizada: «Sí, lánzala»):
docs/audit/legacy-forecast-candidates-2026-12-05-e48c4ab8.md. Las fases 2 a 5
y las decisiones 3 a 8 están en docs/FORECAST_CHART_PLAN.md. El propietario
dijo que la banda «no es muy útil» y aceptó revisar la decisión 7 (decisión 9:
el historial de bolus_ai vale como base de medida y la línea se dibuja solo
hasta el plazo en el que gane). Cuatro meses de bolus_ai, ajuste con tres y
medida con el último, solo agregados (`scripts/shadow/forecast_personal_model.sql`
y `forecast_personal_fit.py`). La fórmula corregida con lo observado (idea de
Loop) se descarta: 37 frente a 21 mg/dL a 2 h. Un modelo ajustado con sus
lecturas (nivel de ahora y cambio de 15 y 30 min) gana a «se queda igual» en
los tres plazos y contextos (2 h: 17,2 frente a 20,7). No predice hipos ni
simula un bolo.
LÍNEA DE TENDENCIA HECHA (2026-12-05, ADR 0076; el propietario: «Apliquemos lo
en la app»): `engine.forecast.GlucoseTrend` (reglas `glucose-trend-v1`) ajusta
ese modelo en el teléfono con sus lecturas guardadas (últimos 90 días, mínimo
una semana; nada se copia de bolus_ai) y la tarjeta «Glucosa futura» de Inicio
y Predicción dibuja la línea con su margen; sin línea, la banda de antes y la
causa. Diagnóstico enseña el ajuste y su medida en el último cuarto del
periodo. Informativa, no entra en ningún cálculo. Pendiente: releer esa medida
cuando Next tenga varias semanas de lecturas.
USO EN EL PIXEL (2026-12-06, ADR 0077): en Bolo el punto de inyección con el
mapa y el botón que anota la dosis van justo bajo el total y «Calcular bolo»
sube el resultado; «Anotar basal» empieza con la última dosis del registro (en
blanco tras guardar); `PressFeedback` da vibración, rebote y onda a todo botón
tocado, también tras reconstruirse la pantalla; bajo la línea de tendencia solo
«Hacia dónde va: a las 2 h, alrededor de N mg/dL.». «Más» sin atajos: no hay
«Centro móvil», «Sin conexión», página de Nightscout ni Ajustes → Logs;
«Ajustes del móvil» se llama ahora «MyFitnessPal», «Estado de sincronización»
«Diagnóstico» y «Predicción» «¿Y si…?» (carril y formulario; la gráfica y
«Glucosa futura», solo en Inicio). Siguen vacías, a decidir con el
propietario: Aprendizaje, Sugerencias, Mi perfil y Calculadora de emergencia.
TEXTOS (2026-12-06, ADR 0078): ningún texto de la app nombra `bolus_ai`,
«Legacy» ni «Hermes»; al escribir una ayuda, di qué hace Next, no a qué se
parece. `verify.ps1` falla si un literal de `android/app/src/main` o un recurso
de `res/values` los nombra. El SHA de origen se muestra como «ref.».
Lectura del NAS por Portainer: exec en `bolus_db` SIN terminal (`Tty:false`),
`psql -X -A -t -P pager=off ... </dev/null` y `PGOPTIONS` de solo lectura; con
terminal se queda colgado en el paginador (pasó dos veces).

ENTREGA 2026-11-28 — TECHO DE IOB Y AVISO DE APILAMIENTO (ADR 0033)
Legacy `bcac891`, pasos 4b y 4c de `_calculate_core`, en el motor
`0.7.0-candidate`, conjunto v4, códec v5, con 28 vectores
(`capture_iob_ceiling_vectors.py`). Paso `iob_ceiling` entre IOB y ejercicio:
si IOB + bolo supera el techo, recorta primero la parte inmediata y deja a la
extendida el resto. El aviso de apilamiento no cambia la dosis. Perfil con
esquema de contenido 5: `max_iob` (U) y `min_bolus_interval` (min, entero) en
`profile_limits`, sin migración de base y sin defaults; `0` desactiva la regla.
Techo sin declarar: bloquea en ese paso (`profile.max_iob.not_configured` o
`.not_in_schema`), nunca «sin límite». Intervalo sin declarar o último bolo
desconocido: aviso `stacking.min_interval_unknown` o
`stacking.last_bolus_unknown`, sin bloqueo. `TestCalculation.lastBolus` lee el
registro local de dosis (dosis activa más reciente, minutos hacia abajo); el
registro es siempre dependencia del resultado guardado. La sombra repite el
techo del rastro. Observado y copiado sin corregir: el redondeo va después del
techo y puede superarlo. UN PERFIL GUARDADO ANTES NO DECLARA EL TECHO: el
cálculo de prueba queda bloqueado en «C1) Techo de IOB» hasta guardar y
confirmar una versión nueva que lo declare, aunque sea 0. Las pruebas que
quieran un total deben declarar `MAX_IOB` y `MIN_BOLUS_INTERVAL` en su perfil.

EDITOR DE FRANJAS SIMPLIFICADO — PETICIÓN DEL PROPIETARIO 2026-11-29 (ADR 0013 §18)
El propietario no pudo configurar las franjas del ratio con el editor anterior
(«el menú es incomprensible»). Ahora cada franja es una fila «Desde HH:MM hasta
HH:MM» con su valor y solo hay tres acciones: «Añadir franja» (una por
parámetro; se escribe la hora de inicio y nace con el valor que había a esa
hora), «Cambiar la hora de inicio» y «Quitar la franja» (operación nueva
`SegmentOperation.Remove`: la vecina cubre el intervalo con su valor y el de la
quitada se descarta). Fuera de la pantalla: dividir, cambiar fin y unir. Modelo,
huella y almacenamiento sin cambios. `ClinicalProfileModel.PanelKind` es ahora
`ADD`, `MOVE_START`, `REMOVE`; etiquetas `profile:add:<parámetro>`,
`profile:move_start:<clave>` y `profile:remove:<clave>`. No volver a añadir
acciones redundantes por franja.

AVISOS DE POLÍTICA FUERA DE LAS PANTALLAS — DECISIÓN DEL PROPIETARIO 2026-11-28
«La app está llena de mensajes de Política de validación, todo eso se debe
eliminar, sobra, ya que es una app privada nuestra». Retirados de Inicio, Bolo,
Comidas y Ajustes: la franja fija «En desarrollo · cálculo y tratamientos
bloqueados», «vigencia sin política aprobada», «hora de medida no verificada»,
«no aprobada para uso clínico», la procedencia del conjunto aprobado, «PRUEBA ·
NO UTILIZAR PARA TRATAMIENTO», «Perfil · no se usa para calcular», «Cálculo
todavía bloqueado» y los de comidas. Solo cambia la presentación: bloqueos,
códigos, persistencia y motor siguen igual; las causas reales y la antigüedad de
la lectura siguen visibles; Diagnóstico conserva sus líneas. Regla en AGENTS.md
§3 («Avisos de política en la interfaz») y constancia en los ADR 0014 §17, 0023
y 0024. No volver a añadir avisos de ese tipo a las pantallas. Las menciones
anteriores de este documento a esos textos son antecedentes.

ENTREGA 2026-12-03 — IOB Y ÚLTIMO BOLO EN INICIO, E HISTORIAL (ADR 0036)
Inicio muestra el IOB del motor único (`TestCalculation.iob` con la acción de
la insulina de los ajustes y el registro local de dosis), el último bolo
(`TestCalculation.lastBolus`) y las tres dosis más recientes. COB: «Sin dato»,
porque Next no tiene regla de COB. Un valor ausente dice su causa bajo las
celdas y nunca es `0`. Inicio inicia la lectura del perfil con `ensureLoaded`
(precisión del ADR 0017 §14). Historial (`HistoryText`, `HistoryScreen` en
`ui/ActivityBlock.kt`) lista el registro por días en solo lectura, con totales
de insulina por día y de 7 días, anuladas marcadas y el registro del cálculo
desplegable; anotar y anular siguen en Bolo. Sin esquema ni regla nuevos.
Legacy `e48c4ab` (`HistoryPage.jsx`, LEGACY_SOURCE_MAP §11). Falta frente a
Legacy: macronutrientes y notas por registro, periodo a medida, edición y
«Guardar como favorito». La comida con su hora y el COB llegaron en la
entrega siguiente (ADR 0037).

ENTREGA 2026-12-03 — REGISTRO DE COMIDAS Y COB (ADR 0037)
Decisión del propietario: «el COB debe de estar igual que en bolus_ai»; no
volver a preguntar qué regla. `engine.cob.CandidateCob`: lineal de 4 h de
Legacy `e48c4ab` (`compute_cob_linear`), 10 vectores
(`capture_cob_vectors.py`, reproducidos por verify). Bloquea si el historial no
cubre 4 h, hay entrada futura o es desconocido; nunca 0 g por ausencia. No se
portan la fusión de duplicados ni `carbcurves` (el propietario confirmó que
producción no define `COB_MODEL`: es el lineal por defecto). `shared/meal-log` y
`meallog/SqliteMealLog` (`meal-log.db` v1): inicio del registro, comida
(hidratos obligatorios, fibra/grasa/proteína/nombre opcionales y desconocidos
si faltan) y anulación. `MealActivity` traduce el registro a `CarbHistory` y la
comida de un cálculo a una nota. Bolo: bloque «Registro de comidas (local)» y
la comida del cálculo se anota tras su dosis (`m-<id de la dosis>`). Inicio:
COB en gramos enteros. Historial: comidas por día y totales del periodo, sin
sumas parciales. El paso siguiente de esta línea es el pronóstico (LF-015),
que sigue esperando las decisiones del §14 de su informe; fuera de ella,
entrega dual o extendida.

USO EN PARALELO SIN BLOQUEOS DE PANTALLA — DECISIÓN DEL PROPIETARIO 2026-12-03
«Ves desactivando todos los bloqueos; la intención es ir utilizando las dos en
paralelo para comparar resultados y funciones». Bolo ya no muestra «Cálculo
bloqueado» ni los botones desactivados «Calcular bolo»/«Confirmar y registrar»
(etiquetas `blocked:calculate` y `blocked:confirm` retiradas); el cálculo se
llama «Cálculo del bolo» y una dosis anotada desde él es «calculada». No cambian
los bloqueos fail-closed, los códigos, el motor ni `usableForTreatment`.
`bolus_ai` sigue siendo el único que escribe en Dexcom y Nightscout; el relevo
exige autorización expresa. Regla en AGENTS.md §3. No volver a añadir botones
bloqueados ni rótulos «de prueba» a las pantallas.

ENTREGA 2026-12-03 — BOLO DUAL Y PLAN DE LA SEGUNDA DOSIS (ADR 0038)
Decisiones del propietario, no volver a preguntar: reparto por porcentaje como
la web de `bolus_ai`, un solo tiempo («minutos hasta la segunda dosis»),
caducidad del plan a las 6 h y auto-activación con grasa ≥ 15 g o proteína
≥ 20 g. `CandidateResult.delivery` (motor `0.8.0-candidate`, conjunto v5,
códec v6, 16 vectores) y `DualSplit` (14 vectores de `create_plan`).
`CandidateRequest.dualDelivery` no cambia el total. Perfil con esquema de
contenido 6: `dual_default` (0/1), `dual_percent_now`, `dual_second_dose_after`;
sin ellos solo el bolo dual queda no disponible. `DualDelivery` (application)
resuelve la entrega; `shared/insulin-history/DualPlan.kt` y
`doses/SqliteDualPlans` (`dual-plans.db` v1) guardan el plan; `DualReminder`
pone una alarma inexacta y un aviso local; `DualReminderReceiver` es el segundo
receptor que admite `verify.ps1`. Inicio: panel «Segunda dosis del bolo dual».
Pendientes anotados por el propietario: revisar el diseño de la pantalla de
Bolo (sale como lista de texto, sobre todo tras «¿Qué vas a comer?») y, en un
hilo aparte, revisar a fondo el pronóstico de `bolus_ai` antes de portarlo.

DISEÑO DE CALCULAR BOLO — PETICIÓN DEL PROPIETARIO 2026-12-03
«No está muy bien hecho, sale como lista de texto, sobre todo después de ¿Qué
vas a comer?». Bolo es ahora un formulario en tarjetas: `ui/FormKit.kt`
(elecciones lado a lado con la elegida resaltada, campos con nombre encima,
dos por fila) sobre `ProfileViews`. Tarjetas del cálculo: Hidratos, Glucosa,
Insulina activa, Ejercicio, Entrega del bolo y Límites; botón principal
«Calcular bolo»; resultado en tarjeta con total, entrega y avisos, y desglose
plegado (`test_calc:details_toggle`). La comida elegida es una tarjeta de filas
nombre/valor; los registros de dosis y de comidas y la segunda dosis usan el
mismo kit. Solo presentación: etiquetas, datos, reglas y bloqueos no cambian.
`NavigationDeviceTest` guarda además `ui-review/<pantalla>-full.png` con todo
el contenido desplazable para revisar el diseño. No volver a usar botones del
sistema sin estilo ni listas de texto suelto en pantallas nuevas.

ENTREGA 2026-12-04 — CAMPOS EN BLANCO Y CÁLCULO SIN GLUCOSA (ADR 0039)
Decisión del propietario tras ver «Total bloqueado» con campos vacíos: como
`bolus_ai`. Formulario manual: hidratos, fibra, grasa y proteína en blanco = 0
(`blankIsZero` en `TestCalculation.quantity`); una comida elegida sigue con sus
desconocidos. Sin glucosa: el motor (`0.9.0-candidate`, conjunto v6) da
corrección 0, dosifica la comida y avisa `glucose.unavailable_no_correction`;
8 vectores (`capture_no_glucose_vectors.py`). IOB desconocido sigue bloqueando,
nunca 0: no volver a proponerlo. `TestCalculationModel.preselect` elige Dexcom y
el registro de dosis cuando pueden responder, hasta que el usuario elige. La
tarjeta de un total bloqueado muestra `TestCalculationText.blockedCauses` (solo
causas reales, en claro). Comida elegida: notas a ancho completo, plegadas a 3
líneas (`selection:notes_toggle`). Regla en AGENTS.md §3.

SIGUIENTE
- Teléfono: cálculo con perfil real confirmado (P6) y actualización sobre un
  perfil v2 real existente (P7 de la validación de límites). B1 tiene evidencia
  preliminar de tres lecturas en dos mensajes, pero sigue sin aprobarse: no
  activar selección por timestamp ni vigencia clínica. No repetir I-3 ni las
  pruebas ya ejecutadas sin cambios que lo justifiquen. En esta sesión Codex
  hizo las pruebas del Pixel mientras Claude avanzaba desde la nube, sin
  modificar la implementación de perfil o motor de Claude.
- Modo sombra (fase 9, ADR 0030): ejecutado el 2026-11-28 con los 325
  cálculos reales de Legacy: 318 comparables, 318 coincidencias, 0 diferencias,
  7 no comparables por reducción de ejercicio
  (docs/validation/shadow-replay-real-data-2026-11-28.md). El propietario
  autorizó leer la base del NAS por Portainer, solo `SELECT`; usar `psql` sin
  terminal y con `-P pager=off`, o se queda colgado. Los 7 con ejercicio ya
  coinciden (ADR 0031). Repetir la exportación cuando haya más cálculos. Triar cada `MISMATCH` y añadir su
  prueba. Los datos
  reales y el detalle no entran en el repositorio; solo el resumen de
  recuentos. Legacy también está instalada en el Pixel y puede consultarse en
  solo lectura. La sombra en vivo en el móvil y la comparación de lo escrito
  en Dexcom y Nightscout quedan para cuando Next tenga escritura, que nacerá
  con interruptor apagado por defecto.
- Después: entrega dual o extendida (el techo de IOB y el intervalo mínimo
  entre bolos ya están, ADR 0033). MyFitnessPal (fase 8, LF-011) está
  cubierto desde el 2026-11-29; no queda nada pendiente de esa fase salvo
  vigilar unos días que `bolus_ai` sigue importando.
No repetir las decisiones ya aprobadas.

CONTINUACIÓN ACTIVA — 2026-10-12
El propietario pide reducir fricción y entregar capacidades completas. Aplica
docs/EXECUTION_PLAN.md §3.3: decisiones técnicas reversibles autónomas, ADR solo
cuando corresponda, preguntas necesarias agrupadas y evidencia sin duplicación.
Se mantienen los controles clínicos y las pruebas obligatorias.

NO PERDER FUNCIONALIDADES DE LEGACY — 2026-10-12
Next debe conservar todas las capacidades actuales de `bolus_ai` o suplirlas
con equivalentes probados. Telegram puede sustituirse si hace falta, pero sus
casos de uso deben quedar cubiertos. El enlace con MyFitnessPal está incluido;
la entrada manual de respaldo no reemplaza esa integración. «Opcional» significa
que no bloquea el flujo local, no que se pueda excluir del producto final.
Mantén la cobertura en docs/audit/legacy-functional-inventory.md, revalidando
fuentes contra el SHA remoto de Legacy fijado en cada lote. Audita los flujos
reales del bot y sus enlaces, sin asumir que todo MyFitnessPal pasa por Telegram.
Por capacidad registra equivalente Next, estado y prueba del recorrido completo,
incluidos usos remotos cuando existan. Actualiza la matriz junto al desarrollo;
no retrases recepción ni cálculo de prueba por otra auditoría global previa.
No declares completa la sustitución mientras queden funcionalidades sin cubrir.
El rumbo es sustituir `bolus_ai` para dejar de ejecutarlo en NAS y Render,
con todas sus funciones. Next debe asumir la lógica y el estado operativo;
no dar una capacidad por migrada si necesita el backend Legacy encendido.
Conservar las conexiones online con proveedores externos cuando correspondan.
No apagar ni modificar producción durante esta convivencia.

CÁLCULO DE PRUEBA AUTORIZADO — 2026-10-12
El propietario autoriza avanzar con lecturas reales y cálculos durante el
desarrollo; no utilizará la app para tratamiento hasta finalizarla. Aplicar
AGENTS.md §3, «Autorización de desarrollo y pruebas». Implementar el motor único
y su recorrido de prueba sin esperar al cierre de Dexcom ni pedir de nuevo
permiso para desarrollar. Se admiten reglas candidatas observadas y trazadas,
con validación pendiente explícita. Conservar las limitaciones de las lecturas
reales; los resultados son pruebas no utilizables para tratamiento. No inventar
valores ni reglas; bloquear solo lo que dependa de un dato ausente. No habilitar
tratamientos reales ni escrituras a Legacy. Las prohibiciones históricas de
«cálculo» se refieren al uso terapéutico y no bloquean esta autorización de prueba.

DEXCOM INSTALADA: NO MODIFICAR
El propietario confirma que Dexcom ya está modificada, funciona y la utiliza
`bolus_ai`. Next debe aprovechar ese mismo transporte como sustituto de Bolus AI.
No pedir cambios, recompilación, reinstalación ni `setShareIdentityEnabled(true)`
en Dexcom. La adaptación corresponde a Next. Identificar y archivar la APK
instalada es una operación de solo lectura, no una obligación de reconstruirla.
La política de recepción de Next ya no exige identidad compartida: el ADR 0023
la sustituyó por la puerta del conjunto de permiso aprobado. No simular esa
identidad ni llamar autenticación por mensaje a verificar una APK instalada.
Este cambio de alcance no habilita tratamiento.

RECEPCIÓN Y PRESENTACIÓN TÉCNICA APROBADAS — 2026-10-12
El propietario respondió «sí» al paquete de decisiones del ADR 0023
(docs/adr/0023-dexcom-existing-transport-trust.md): L2, I-1 a I-8, B1 a B5,
C1 a C7 y D2, según su registro de aprobación. No repetir esas preguntas.
Conjunto aprobado: Dexcom, Legacy, reloj y Next. I-2 **b**: Dexcom conserva
paquete, versión 4537 y firmantes exactos; Legacy y reloj permiten versiones
nuevas con paquete y firmantes aprobados. Next sin ancla de versión. Los UID
del inventario son observados; resolver UID/perfil actual en cada comprobación.
I-4: riesgos residuales aceptados solo para recepción y presentación técnica,
sin cálculo ni tratamientos. No atribuir cada mensaje a Dexcom.
I-3: `QUERY_ALL_PACKAGES` autorizado únicamente si la prueba en el Pixel
demuestra que hace falta; si no se demuestra cobertura, bloquear.
B4 **b**: fuera de 1..400, aviso sin número. C5 **a**: mostrar antigüedad y
vigencia pendiente, nunca «actual»; no hay umbral clínico aprobado.
B1 permanece condicionada a validación real y aprobación del informe:
hasta entonces ordenar por recepción y contar tiempo desde recepción,
etiquetándolo, con hora de medida «no verificada».
Anclas en código/PR; permiso de Next por adb durante validación y botón al
cerrar el hito; receiver activable por adb hasta validar. No se ejecutan
acciones sobre el teléfono por este cambio documental.
D1 ya está decidida por el propietario el 2026-10-11: prueba sin Internet con
Wi-Fi y datos móviles apagados, Bluetooth activo y sin activar modo avión,
para no desconectar el sensor G7. Comprobar continuidad de recepción y ausencia
de red validada, también tras reinicio. No volver a pedir esta decisión;
la aceptación del resto procede del registro separado del 2026-10-12.
L1 hecho el 2026-10-11 (docs/validation/dexcom-installed-inventory-2026-10-11.md):
Dexcom tiene el permiso concedido; titulares actuales Dexcom, Legacy y
`com.wtachtsugar`; Legacy, Next y `com.wtachtsugar` comparten firmante. El ADR
recoge las anclas aprobadas con esos valores y las reglas I-2b.
El propietario ya identificó `com.wtachtsugar`: es su app del reloj para ver
glucosa Dexcom G7; también permite conexión directa al sensor sin Dexcom y
está previsto que retransmita hacia Next. Conservar su permiso e incluirla
en el conjunto aprobado; no volver a pedir qué app es. La retransmisión
del reloj es de respaldo: según el propietario, solo emite cuando falla la
app Dexcom, sin emisión simultánea prevista desde ambas apps. No inventar
criterios de fallo ni tiempos para el cambio de fuente.
La integración
futura requiere contrato y validación propios, sin bloquear el hito Dexcom
actual ni atribuir al productor Dexcom los mensajes de la app del reloj.
La aprobación del 2026-10-12 no autoriza cambios en la app del reloj ni uso
clínico de sus futuras retransmisiones.
El plan aceptado de recepción y presentación está implementado (ADR 0023,
pasos 1 a 6). Falta la recepción real verificada en el Pixel. No encadenar
nuevas PR de diagnóstico o endurecimiento sin un hallazgo o riesgo concreto.

El detalle que sigue conserva antecedentes de entregas; el estado de integración
se comprueba en GitHub y origin/main, no se deduce de esos antecedentes.

OBJETIVO DEL PROYECTO
Recrear Bolus AI en móvil con cálculo, perfil, IOB, comidas e historial locales.
El camino crítico debe funcionar sin NAS ni Render. Seguridad > consistencia >
disponibilidad > comodidad.

ESTADO REAL
Mis platos y Comidas permiten crear, editar y recuperar borradores versionados.
Bolo muestra una revisión seleccionada con campos exactos, ausencias, base,
identidad y origen, y permite retirarla. Cada plato o borrador permite consultar
y restaurar revisiones como revisión nueva con `restored_from`. SQLite de comidas
sigue en v3 (ADR 0008 a 0011).

Ajustes → Cálculo captura el perfil clínico local (ADR 0012, aceptado con las
ocho recomendaciones de su sección 12 y la regla de unidades 4.4). Módulo
`shared/clinical-profile` y base propia `clinical-profile.db` v3 (v2 en la
parte 1 del ADR 0014; v3 añade los límites del ADR 0025): versiones append-only con triggers, huella
SHA-256 canónica revalidada al leer, origen `manual`/`restored` (`system_proposal_accepted` reservado y rechazado), fecha y
escritor. Unidad de glucosa (mg/dL o mmol/L) y zona IANA declaradas por versión.
`carb_ratio` (g/U), `insulin_sensitivity` y `glucose_target` por franjas
completas en el modelo. Decimal canónico no
negativo, 6 enteros y 3 decimales como límite de representación, no clínico.
«Sin configurar» distinto de `0`. Cambiar de unidad vacía ISF y objetivo y exige
guardar esa versión sin valores dependientes. Nada se convierte. Restaurar crea
una versión nueva sin tocar las anteriores. Conflicto e idempotencia como en
comidas. Auto Backup sigue desactivado y verify.ps1 lo comprueba junto con que el
motor y `ReadOverview` no dependen del perfil.

El editor de franjas (ADR 0013, aceptado con T1 a T5) divide, une solo franjas
con valor exactamente igual, mueve límites compartidos y edita el valor de cada
franja. Cobertura 00:00–24:00 por construcción, 24 h, 1 minuto sin redondeo,
`24:00` solo como fin. Las operaciones puras viven en `ProfileSegments.kt` e
identifican franjas por intervalo (`stale_segment` si ya no existe). Franjas
adyacentes iguales se conservan y solo se unen por acción explícita. Cambiar de
unidad conserva las fronteras de ISF y objetivo, vacía sus valores y bloquea su
estructura hasta guardar. Máximo de 48 franjas solo para dividir. «Modificada»
es estado derivado del editor, fuera de la huella. Paneles en línea que
sobreviven a la recreación. Sin cambios de esquema.

Ajustes → Cálculo permite además revisar en solo lectura la última versión
guardada, confirmar sus datos y retirar esa confirmación como acciones
separadas, con historial de confirmaciones (ADR 0014, partes 1 y 2 integradas).
Confirmar datos no aprueba uso clínico.

Consulta docs/adr/0012-local-clinical-profile.md,
docs/adr/0013-clinical-profile-segment-editor.md,
docs/adr/0014-clinical-profile-confirmation-eligibility.md,
docs/validation/profile-segment-editor-2026-09-28.md,
docs/validation/profile-confirmation-domain-2026-10-03.md y
docs/validation/profile-confirmation-ui-2026-10-03.md.
Comprueba el CI del SHA exacto integrado antes de empezar. Como antecedente,
la PR #42 integró la implementación del ADR 0017 (merge commit
929d5c137feb2329dd3792d33f3653f6a05ff3cb, Verify 37901021591 en verde),
aprobada por el propietario el 2026-10-09 en el HEAD
779b9f25bac31d56ce5594bf8c31403499dc616c. Su registro documental llega en una
PR posterior: comprueba el SHA exacto de `origin/main` y su CI.
Esta entrega no consultó ni modificó Legacy. Su última auditoría documentada
continúa fijada en f5417721d8019a9831126f4d843edfc4de87653d; no afirmes que ese
SHA sigue siendo el main remoto sin comprobarlo si necesitas nueva evidencia.

LÍMITES
La confirmación de datos existe en dominio, base local (parte 1 del ADR 0014) y
pantalla (parte 2). No aprueba uso clínico. Desde el ADR 0024 el cálculo de
prueba de Bolo usa la última versión, y solo si está confirmada, con sus límites
del ADR 0025. `ReadOverview`, IOB, recomendación y tratamiento siguen sin usar el
perfil. Desde el ADR 0017 sus detalles técnicos y los de Diagnóstico leen el
perfil solo para mostrar sus causas, sin modificar versiones, franjas ni
eventos (la apertura de SQLite puede crear o migrar el esquema). Los límites
del ADR 0025 los introduce el usuario, sin rangos aprobados. No hay DIA, curva,
conversión de unidades, propuestas del sistema, aprendizaje,
exportación/importación, sync ni perfiles alternativos. La
resolución de franjas en cambios de hora queda para el ADR del motor. Los macros
de comida son textos sin validar/convertir; ausencia nunca equivale a cero. La
recepción Dexcom existe (ADR 0023), pero no se ha verificado con el sensor real.
No hay IOB local, catálogo ni historial clínico. iOS sigue pendiente de
verificación. El tratamiento y la aprobación clínica siguen bloqueados.
Avisa al propietario antes de usar el móvil: otro proceso puede estar probando
en él, y `verify.ps1` exige un único dispositivo en adb. Las pruebas USB necesitan el Pixel desbloqueado y con la pantalla encendida
durante toda la ejecución. Enviar `adb shell input keyevent KEYCODE_WAKEUP` cada
10 s mientras corre verify.ps1 lo evita sin cambiar ajustes. Toda clase nueva de
instrumentación debe añadirse a la lista `-e class` de scripts/verify.ps1.
Toda prueba que lance `MainActivity` (Bolo y Diagnóstico leen el perfil desde
el ADR 0017) o abra Ajustes → Cálculo debe inyectar
`MainActivity.profileRepositoryFactory` en memoria o sobre un fichero sintético
(la fábrica devuelve `ClosableProfileRepository`; `ControlledProfileRepository`
de androidTest falla lecturas o escrituras y retiene escrituras). Toda prueba
que visite Diagnóstico debe inyectar además `MainActivity.dexcomLogReader`
(`emptyDexcomLog` de androidTest): `DexcomStorageGuard` rechaza
`dexcom-observations.db` de la app durante la instrumentación y `verify.ps1`
exige la inyección.
`profileTimeZoneRules` y `profileOperationIds` permiten zonas retiradas y
operaciones contadas en pruebas. Una base con un trigger sintético añadido no
supera la verificación de esquema al abrirse de nuevo: cuenta filas en crudo.
En Windows, los XML de recursos están en CRLF en la copia de trabajo: al editarlos
con scripts conserva los finales de línea o `git diff --check` fallará.

ADR 0014 — CONFIRMACIÓN DE DATOS DEL PERFIL (partes 1 y 2 integradas)
ADR 0014 (docs/adr/0014-clinical-profile-confirmation-eligibility.md), aceptado
el 2026-10-03 con C1 a C9 según su recomendación (C7 como solución
provisional). Confirmar datos es revisar una versión guardada identificada por
número y huella. No aprueba límites, vigencia ni aptitud para calcular o tratar.

Parte 1 integrada en `main` mediante la PR #32 (rama
`claude/profile-confirmation-domain`). Véase
docs/validation/profile-confirmation-domain-2026-10-03.md:
- `shared/clinical-profile`: `ProfileCompleteness.kt` (faltas deterministas,
  `0` configurado, zona comprobada con `TimeZoneRules`, sin límite de 48),
  `ProfileConfirmation.kt` (`OperationId`, puerto `OperationIds`, eventos
  `confirm`/`revoke`, contrato 1, `ProfileRecord.validate`,
  `ConfirmationPolicy`) y `ProfileGate.kt` (`ProfileGateState` E1 a E11,
  `ProfileGateCodes`, `ConfirmationOutcome` con `replayed` y estado vigente,
  `PendingConfirmations.resolve`). `ClinicalProfiles` añade `readState`,
  `confirmRequest`, `revokeRequest`, `record` y `resolvePending`. El puerto añade
  `readRecord` y `appendConfirmation`. Códigos `profile.confirmation.*` en
  `ProfileFailure`.
- Android: `clinical-profile.db` v2. `ClinicalProfileSchema.kt` congela
  `SCHEMA_V1` (huella fijada en `ClinicalProfileSchemaTextTest`) y
  `V2_ADDITIONS`, y verifica por definición al abrir y al migrar.
  `ClinicalProfileRows.kt` es el códec estricto de filas. `save`, lecturas y
  `appendConfirmation` validan versiones y eventos en una transacción
  exclusiva. `AndroidOperationIds` (usado por la pantalla desde la parte 2).
- Pruebas: 87 comunes y `OK (98 tests)` en dispositivo, con
  `ClinicalProfileConfirmationDeviceTest` en `verify.ps1`. Las pruebas que
  manipulan filas recrean el trigger con su texto exacto. Si no, la apertura
  falla con `unsupported_schema`.
Parte 2 integrada en `main` mediante la PR #33 (rama
`claude/profile-confirmation-ui`, merge commit
`89404989e451a3cc1899df309caedc759bdfdc44`, Verify 37131464837 en verde), tras
la revisión del propietario y una corrección. Véase
docs/validation/profile-confirmation-ui-2026-10-03.md:
- `ClinicalProfileModel` lee con `readState()` y presenta `ProfileGateState`
  (E1 a E11). Revisión de solo lectura desde una lectura nueva, ligada a
  versión, huella y último evento, con todas las franjas y los `0` destacados.
  Bloqueada con cambios, textos pendientes, panel abierto o cambio de unidad.
  Confirmar y retirar separados, `operation_id` una vez por intención con
  `OperationIds`, petición completa en el estado guardado, recreación con
  `resolvePending`, `replayed` nunca como reconfirmación, historial con
  confirmadas, retiradas y superadas. Bolo: «Perfil · no se usa para calcular».
- Pruebas: `ClinicalProfileConfirmationUiDeviceTest` (17) en `verify.ps1`.
  Corrección de revisión: al resolver una operación pendiente se borra el aviso
  anterior antes de leer; regresiones de escritura fallida, estado guardado,
  recreación, lectura fallida y recuperación para confirmar y retirar.
  `verify.ps1` comprueba también que `ScreenRenderer` no referencia el perfil.
En aquella entrega ni Bolo, `ReadOverview` ni el motor leían el perfil. Desde el
ADR 0024 el cálculo de prueba de Bolo lo traduce a entradas explícitas del motor. La traducción del estado
del perfil a `input.profile.*` existe solo en el módulo del ADR 0015, sin
consumidores. Sin cambios de esquema, serialización ni huellas.

ADR 0015 — CONTRATO DE INDISPONIBILIDAD DEL PERFIL (implementado e integrado)
docs/adr/0015-profile-unavailability-contract.md, aceptado el 2026-10-03 con D1
a D10 (opción C) e integrado como documentación mediante la PR #35. El
propietario autorizó después implementarlo. La implementación está en la rama
`claude/profile-unavailability-v2` (PR #36), aprobada por el propietario e
integrada en `main` mediante el merge commit
`a57d2e5ce6497220a54e3ae632087c688a13f002` (Verify 37142410544 en verde). Véanse
docs/contracts/unavailable-input-v2.md,
docs/validation/profile-unavailability-v2-2026-10-03.md y la sección 13 del ADR:
- `shared/bolus-engine`: contrato v2 aditivo (`UnavailabilityReasonV2`,
  `InputUnavailability`, `InputUnavailabilityReport`,
  `InputUnavailabilityErrors`). 53 combinaciones admitidas, `unconfirmed` solo
  para `profile`, elevación total de las 52 de v1, detalle validado (gramática,
  128 caracteres, 16 detalles), rechazos con identificador estable, copias
  defensivas, unión de detalles sin recorte y `@Throws`. v1 congelado.
- `shared/profile-unavailability`: módulo común nuevo con
  `ProfileUnavailability.report(ProfileGateState)` (secciones 6.1 y 6.2).
  Depende del perfil y del contrato. Su único consumidor es la pantalla del
  perfil (ADR 0016): `verify.ps1` fija la lista cerrada de ficheros de Android
  que pueden usarlo. `Unreadable` con un fallo que no es de
  lectura se rechaza con `profile_unavailability.unreadable_reason_not_supported`
  (decisión D11, aprobada por el propietario, ADR 0015 §13).
- D7: `ReadOverview` emite `input.profile.policy_not_approved` estático, sin
  leer el perfil. Bolo lo muestra en «Detalles técnicos».
- Pruebas: motor 34, perfil 87, comidas 17, traductor 25, Android 44 y
  `OK (115 tests)` en dispositivo. `PublishedContractV2Test` compara las tablas
  del documento del contrato con el código.
- Swift ampliado y sin ejecutar: **iOS no verificado** (ADR 0004).

ADR 0016 — PRIMER CONSUMIDOR DEL INFORME DEL PERFIL (aceptado, A integrada)
docs/adr/0016-profile-unavailability-consumer.md conecta el traductor del ADR
0015 solo con la pantalla del perfil (Ajustes → Cálculo), como bloque técnico
plegado. Aceptado el 2026-10-04 con A1 a A6, A4 precisada (solo se captura el
rechazo conocido del traductor) y B1 solo como planificación: Bolo sigue sin
conectarse. Integrado como documentación mediante la PR #38. La opción A,
aprobada por el propietario, está integrada en `main` mediante la PR #39
(merge commit `c583e6a3cdeb34fb4ddaf75bbcffdc620c629f0b`, Verify 37177820636 en verde). Véanse la sección 11 del ADR y
docs/validation/profile-unavailability-screen-2026-10-04.md:
- `ProfileUnavailabilityBlock` (puro) y `ClinicalProfileModel.unavailability`,
  derivada de `gate` en cada acceso. `gate` nulo se traduce como E1.
- `ClinicalProfileScreen` añade el bloque (tags `profile:unavailability` y
  `profile:unavailability:toggle`) en la vista principal. `MainActivity`
  recuerda si está abierto sin guardarlo: se pliega tras recreación.
- `ClinicalProfileUnavailabilityDeviceTest` en la lista de `verify.ps1`.

ADR 0017 — INFORME DEL PERFIL EN BOLO Y DIAGNÓSTICO (implementado e integrado)
docs/adr/0017-bolo-profile-unavailability-details.md, aceptado el 2026-10-04
con B2 a B10, la ampliación a Diagnóstico y la sección 14: `ensureLoaded()`
solo en las pantallas autorizadas, resolución de pendientes solo de lectura,
cero escrituras del perfil (versiones, franjas y eventos) al abrir Bolo o
Diagnóstico, aunque la apertura de SQLite puede crear o migrar el esquema, y
E1 antes del resultado en un
modelo nuevo. Integrado como documentación mediante la PR #41. Implementación
aprobada por el propietario e integrada mediante la PR #42 (merge commit
`929d5c137feb2329dd3792d33f3653f6a05ff3cb`, Verify 37901021591 en verde).
Véanse la sección 15 del ADR y
docs/validation/bolo-profile-details-2026-10-04.md:
- `ui/BlockingDetails.kt` (puro): un único informe v2 con glucosa, IOB y comida
  elevadas y las causas del perfil. `destinations` = `BOLUS`, `MANUAL`,
  `OFFLINE_BOLUS`, `DIAGNOSTICS`.
- `MainActivity`: `ensureLoaded()` solo para esos destinos, nunca `retry()`.
  `blockingDetailsOpen` sin guardar. `ScreenRenderer` recibe `BlockingView`.
- `verify.ps1`: usuarios cerrados del modelo y de `ensureLoaded`, destinos
  exactos y toda clase de instrumentación que lance `MainActivity` debe
  inyectar un repositorio de perfil sintético.
- Pruebas: Android JVM 57 y `OK (131 tests)` en dispositivo, con
  `ProfileStorageGuardDeviceTest`. La instrumentación usa
  `ProfileIsolationTestRunner`.
- La primera ejecución en dispositivo abrió la `clinical-profile.db` propia
  de la app en el Pixel desde tres pruebas de comidas. Está vacía y se
  conserva por decisión del propietario. Desde entonces
  `ProfileIsolationTestRunner` activa `ProfileStorageGuard` y la
  instrumentación falla explícitamente si una fábrica falta o apunta a la base
  real (`ProfileStorageGuardDeviceTest`).
- `verify.ps1` lee con `aapt2` el manifiesto empaquetado de `app-debug.apk` y
  del APK de pruebas (resultado fusionado, incluida la variante `src/debug`).
  Rechaza `Application` propia, factoría de componentes distinta de
  `androidx.core.app.CoreComponentFactory` y providers, porque Android los
  crea antes de la barrera. Exige que el APK de pruebas instrumente esa app con
  `ProfileIsolationTestRunner` y no instala si los APK cambian tras comprobarlos.
  Se autoprueba con manifiestos sintéticos en
  `scripts/fixtures/instrumentation-isolation/`. Si una dependencia nueva añade
  un provider, verify falla: no la amplíes sin decidir cómo aislarla.

ADR 0018 — PARSER ESTRUCTURAL DEL PAYLOAD DEXCOM G7 (implementado)
docs/adr/0018-dexcom-g7-payload-parser.md, aceptado el 2026-10-11 con D1
(rechazar el lote entero), D2 (campos desconocidos listados por nombre, no
bloquean), D3 (duplicado idéntico se colapsa, mismo timestamp con otro
contenido es conflicto) y D4 (valor solo estructural, sin rango; el 1..400 del
productor no se copia). Módulo KMP `shared/dexcom-g7-payload`, solo objetivo
JVM: `DexcomG7Payload`/`PayloadValue` (copia tipada sin `Bundle`),
`DexcomG7PayloadParser.parse(payload, authenticatedPackage)`, lecturas siempre
`NOT_APPROVED_FOR_USE` y códigos `dexcom_g7.payload.*`. `verify.ps1` impide
que dependa de motor, perfil, comidas, Android o Java y que nadie fuera del
módulo lo use. 21 pruebas JVM. Véase
docs/validation/dexcom-g7-payload-parser-2026-10-11.md.

ADR 0019 — COMPOSICIÓN DE RECEPCIÓN DEXCOM G7 (implementado)
docs/adr/0019-dexcom-g7-reception-composition.md, autorizado por el
propietario el 2026-10-11 con T1 a T6 como decisiones técnicas revisables.
`glucose/dexcom/DexcomPayloadExtras.kt` (`ExtrasView`, `BundleExtrasView`,
`Intent.readDexcomPayload()`, sin conversión de tipos, `BadParcelableException`
→ mensaje ilegible) y `DexcomG7Reception.kt` (autentica, lee una vez, parsea
con el paquete autenticado; `SenderRejected` → motivo del autenticador,
ilegible o rechazado → `parse_failed`, observado → `policy_not_approved`).
`verify.ps1` fija la lista cerrada de ficheros que usan el parser o la
composición. JVM 12 pruebas nuevas; `DexcomBundleExtrasDeviceTest` (3) en la
lista de instrumentación, 3/3 superadas en el Pixel el 2026-10-11. Véase
docs/validation/dexcom-g7-reception-composition-2026-10-11.md.

ADR 0020 — REGISTRO LOCAL DE OBSERVACIONES DEXCOM G7 (implementado)
docs/adr/0020-dexcom-g7-observation-log.md, aceptado el 2026-10-11 con E1
(lecturas y rechazos sin contenido), E2 (conflicto enlazado, nunca
sobrescribir), E3 (huella SHA-256 del transmisor) y E4 (sin borrado; retención
pendiente). E5 a E9 técnicas: rechazos del emisor no se guardan, duplicado =
contenido idéntico a cualquier observación de la clave, prefijo de dominio en
la huella, reloj inyectado solo para sellar, emisor autenticado (paquete,
versión, firmantes) guardado con cada mensaje. `ObservationLog.kt` (común) y
`glucose/dexcom/storage/` (Android, `dexcom-observations.db` v1 con triggers
append-only, índice único parcial y trigger de conflicto). JVM 18 pruebas
nuevas; `SqliteDexcomObservationStoreDeviceTest` (8 en la entrega del ADR 0020;
9 existentes desde la PR #47, que añadió una del ADR 0021), 9/9 superadas en el
Pixel el 2026-10-11. Véase
docs/validation/dexcom-g7-observation-log-2026-10-11.md.

ADR 0021 — REGISTRO DEXCOM EN DIAGNÓSTICO (implementado)
docs/adr/0021-dexcom-log-diagnostics-view.md, aceptado el 2026-10-11 con F1
(solo recuentos y estado, nunca valores de glucosa) y F2 (solo Diagnóstico,
relectura en cada entrada). F3 a F5 técnicas: bloque plegado sin guardar,
resumen agregado en SQLite (`summary()`) sin cargar el historial,
lectura fuera del hilo principal, y la lectura de producción no crea el
fichero si no existe. `ObservationSummary` (común), `ui/DexcomLogBlock`,
`ui/DexcomLogModel`, `DexcomLogReader` y la costura
`MainActivity.dexcomLogReader`. `verify.ps1` impide que `ScreenRenderer`
conozca el registro. JVM 6 pruebas nuevas; `DexcomLogDiagnosticsDeviceTest`
(3) superadas 3/3 en el Pixel el 2026-10-11. Véase
docs/validation/dexcom-log-diagnostics-2026-10-11.md.
Seguimiento de la revisión independiente de Codex del 2026-10-11 (sección del
ADR 0021 y docs/validation/dexcom-log-read-isolation-2026-10-11.md):
Diagnóstico lee con `summaryOfExisting()`, que comprueba versión y esquema en
una conexión de solo lectura. Así un fichero vacío o v0 ya no se inicializa: da
`unsupported_schema` y conserva sus bytes. `DexcomStorageGuard` aísla
`dexcom-observations.db` en la instrumentación. `DexcomLogIsolationDeviceTest`
(8) está en la lista de `verify.ps1`. Superó 8/8 en el Pixel sobre `2839a57`,
con la instrumentación completa en `OK (154 tests)`.

EJECUCIÓN EN DISPOSITIVO DE LOS ADR 0019 A 0021 (2026-10-11)
`.\scripts\verify.ps1 -DeviceTests` sobre
`cacc8a905f0e3977d9d4fa44f35f7fdb0752dcd3` (merge de la PR #47) en el Pixel 10
Pro Fold (`rango`, Android 17, API 37, build `CP3A.260905.009`), único en
`adb devices`. Salida 0, Gradle `BUILD SUCCESSFUL` e instrumentación
`OK (146 tests)`. Pruebas existentes, ejecutadas y superadas:
`DexcomBundleExtrasDeviceTest` 3/3/3, `SqliteDexcomObservationStoreDeviceTest`
9/9/9 (8 del ADR 0020 y 1 del ADR 0021) y `DexcomLogDiagnosticsDeviceTest`
3/3/3. Sigue sin prueba en dispositivo la rama `BadParcelableException`
(ADR 0019).

ADR 0022 — RECEIVER DEXCOM G7 DESACTIVADO (implementado, preparatorio)
docs/adr/0022-dexcom-g7-receiver-disabled.md, aceptado el 2026-10-11 con R1
(componente `android:enabled="false"`, solo `adb shell pm enable`, Diagnóstico
muestra `dexcom_receiver.component` y `dexcom_receiver.policy`), R2 (sin
`com.dexcom.cgm.EXTERNAL_PERMISSION`: el productor real no descubre a Next) y
R3 (rechazo del emisor sin leer extras ni abrir el registro, E5). R4 a R9
técnicas: acción → autenticación → extras → parser síncrono, almacén abierto
solo tras autenticar y escrito con `goAsync()` en un hilo serie, política de
producción constante `Pending`, UUID como identificadores, exportado sin
`android:permission`. `DexcomG7Receiver.kt` (`DexcomReceiverConfiguration`,
`DexcomReceipt`, `DexcomG7Intake`, receiver y costura `receipts`),
`DexcomReceiverStatus.kt` y `AndroidObservationIds`. El fixture sintético
añade la orden `TRIGGER_G7`. `verify.ps1` exige la forma exacta del receiver
en los manifiestos, ningún valor `com.dexcom.` salvo la acción, política
`Pending` y ninguna subclase, ancla aprobada ni observador en producción. JVM
10 pruebas nuevas; `DexcomG7ReceiverDeviceTest` (8) en la lista de
instrumentación. Véase
docs/validation/dexcom-g7-receiver-disabled-2026-10-11.md.
R10: `DexcomG7Intake.record` convierte las excepciones al abrir, escribir o
cerrar el almacén en `DexcomReceipt.StorageFailed` (glucosa
`persistence_failed`) en lugar de cerrar el proceso. Superó en el Pixel, sobre
`a0698d1`, `DexcomG7ReceiverDeviceTest` 10/10,
`AndroidDexcomSenderEvidenceTest` 8/8 y `DexcomLogDiagnosticsDeviceTest` 3/3,
con la instrumentación completa en `OK (164 tests)`. Véase
docs/validation/dexcom-g7-receiver-storage-failure-2026-10-11.md.
R11 (aprobada el 2026-10-11 sobre `61e5f6f`, decisiones 1a a 5a con los
ajustes de alcance y etapas): en `DexcomG7Intake.accept` ninguna `Exception`
escapa. Cuatro límites separados (fábrica de la fuente y autenticación,
lectura de extras, parser y reloj, este último por la revisión de Codex) dan
`DexcomReceipt.IntakeFailed` con `dexcom_receiver.intake_authentication_failed`,
`intake_extras_failed`, `intake_parser_failed` o `intake_clock_failed`
(glucosa `clock_anomaly`), sin guardar nada. Fallo de autenticación sin extras,
almacén ni reloj. `accept` recibe una fábrica de la fuente
(`DexcomG7Receiver.senderEvidence`) y `DexcomG7Reception` el parser. T3 sin
cambios. Los `Error` (incluido `StackOverflowError` en extras, solo provocable
por un emisor autenticado) siguen cerrando el proceso: riesgo aceptado.
`goAsync()` y `writer.execute` fuera de R11. JVM `DexcomG7IntakeTest` 24/24
en el contenedor. `DexcomG7ReceiverDeviceTest` 11/11 en el Pixel sobre
`d1708f4`, con la instrumentación completa en `OK (165 tests)`. Véase
docs/validation/dexcom-g7-receiver-intake-failure-2026-10-11.md.
Toda prueba que active el receiver debe restaurar
`COMPONENT_ENABLED_STATE_DEFAULT` y toda subclase de prueba debe abrir una base
sintética: `DexcomStorageGuard` rechaza la real.

PENDIENTE DEL PROPIETARIO (ADR 0018 a 0022)
- El contador duradero de fallos del receiver queda fuera del hito por C7 del
  ADR 0023, aprobado el 2026-10-12; no volver a pedirlo para esta entrega.
- Revisar las decisiones técnicas T1 a T6 (ADR 0019), E5 a E9 (ADR 0020), F3
  a F5 (ADR 0021) y R4 a R9 (ADR 0022).
- Para el receiver productivo: L1 hecho y política ADR 0023 aceptada. Queda
  implementarla y probarla en Next, sin cambiar Dexcom. No reabrir la elección
  del productor ni presentar su modificación como un requisito pendiente.

FLUJO DE TRABAJO SIMPLIFICADO (2026-10-11)
El propietario sustituye el paso obligatorio «ADR + preguntas + aprobación»
para cada incremento técnico por entregas funcionales revisables según
docs/EXECUTION_PLAN.md §3.3. Un ADR breve cubre cambios estructurales o de
seguridad relevantes; las decisiones rutinarias dentro del alcance autorizado
se resuelven durante la implementación. Preguntar juntos los puntos clínicos
o de alcance pendientes y aprovechar aprobaciones ya registradas.
Conservar PR a `main` y CI «Verify» (Windows) en verde antes de fusionar. Desde
el 2026-11-28 no se usa Codex: su revisión automática no es puerta de entrega ni
se responden sus hilos; un hallazgo válido se corrige con su regresión. Ese día
el propietario delegó en Claude la responsabilidad del proyecto: decide lo
técnico y fusiona las PR de prueba con verificación local y CI en verde. Siguen
reservadas al propietario la autorización de uso terapéutico y cualquier cambio
en Legacy o producción. No repetir rondas sin cambios o motivos pendientes.
En sesiones cloud sin SDK: instalar Android SDK 36
(commandlinetools + `platforms;android-36`, `build-tools;36.0.0`) en el
directorio temporal y exportar `ANDROID_HOME`; PowerShell 7 portátil sirve para
probar bloques de `verify.ps1` con rutas Linux. Maven Central puede devolver
429: reintentar Gradle. No hay KVM: las pruebas de dispositivo solo las ejecuta
el propietario.

ANTECEDENTES DE ALCANCE (la prioridad actual está al inicio)
Los ADR 0014, 0015, 0017 a 0022 (con R10 y R11) y la opción A del ADR 0016
están implementados. El ADR 0023 ya autoriza recepción y presentación técnica;
el uso clínico sigue sin aprobar. El ajuste de flujo no sustituye esa
aprobación explícita. El
receiver existe desactivado y con política `Pending` (ADR 0022). Antes de la
validación con Dexcom real, Next debe resolver la incompatibilidad de su política
con el productor instalado y registrar sus garantías y limitaciones. Ampliar el
ADR existente para esa entrega (permiso, política compatible y prueba
offline sin cortar el Bluetooth del sensor, según el ADR 0022).
Sin esas puertas, siguen abiertos sin bloqueo externo: el ADR de retención
(E4) y, fuera de Dexcom, P4 (franjas en cambios de hora) y P6
(exportación/importación de copias) del ADR 0012.
La falta de autorización clínica no bloquea trabajo técnico independiente
dentro del objetivo autorizado. Solo decisiones de alcance, clínicas o de
seguridad pendientes requieren aprobación específica. Conectar el traductor con `ReadOverview`, el motor u
otro consumidor exige su propio ADR. Siguen
abiertas como decisiones del propietario, y cualquier avance clínico necesita
antes su ADR: límites clínicos, vigencia (sin política aprobada), resolución de
franjas en cambios de hora (P4 del ADR 0012), exportación/importación de copias
(P6 del ADR 0012), DIA e IOB. Cálculo y tratamiento siguen bloqueados.

TRABAJO
1. Lee AGENTS.md, README, arquitectura, plan y ADRs relacionados. Actualiza origin,
   verifica Git/CI y crea una rama corta desde origin/main.
2. Si necesitas Legacy, consulta primero el mapa de fuentes y fija el SHA
   remoto; acceso exclusivamente de lectura.
3. Define una capacidad completa y sus criterios. Redacta o amplía un ADR si
   cambia arquitectura, contrato relevante o seguridad; agrupa las incógnitas
   que requieran al propietario. No inventes límites ni reabras aprobaciones.
4. Mantén UI, caso de uso y SQLite separados. Conecta Dexcom solo dentro del
   alcance y las puertas aprobadas para el hito. No añadas red, MFP, NAS,
   Render, sync ni autoridad de tratamiento fuera del alcance autorizado.
5. Según el cambio, prueba ausencia frente a cero, franjas incompletas,
   solapadas o que cruzan medianoche, unidad sin reinterpretación, conflicto, reintento idéntico,
   reinicio, fallo de escritura y migraciones si cambian.
6. Ejecuta scripts/verify.ps1 al cerrar la entrega. Añade -DeviceTests cuando
   el comportamiento Android lo requiera, avisando antes de usar el único
   dispositivo autorizado. Usa repositorios sintéticos aislados y no cortes
   la recepción del sensor. No exigir USB para cambios solo documentales.
7. Actualiza documentación, publica mediante PR, integra y verifica CI del SHA
   exacto, ancestralidad en origin/main y árbol limpio.
8. Actualiza la continuación activa con el estado real y el siguiente objetivo,
   enlazando la evidencia sin volver a copiar todo el historial de la entrega.

No repitas auditorías ni copies catálogos.
