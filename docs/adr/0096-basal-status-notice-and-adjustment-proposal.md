# ADR 0096: aviso de «Estado basal» y propuesta de ajuste de la basal

- Estado: **parte 1 aceptada e implementada el 2026-12-07**; **parte 2
  aceptada e implementada el 2026-12-07** con las decisiones del propietario
  de la sección «Decisiones del propietario»
- Fecha: 2026-12-07
- Fase y criterio de aceptación: LF-016 (basal: check-ins, estado y
  recomendaciones) del inventario funcional
- Responsables de decisión: el propietario. A «¿Hay recomendación de algún tipo
  para variar la insulina basal, al detectar cambios en la glucosa durante
  varios días, alertarme?» se le ofrecieron (1) una notificación cuando «Estado
  basal» encuentra algo y (2) un ADR con una regla de ajuste tomada de guías
  publicadas; respondió «Ambas». Claude, lo técnico y la propuesta de la parte 2
- Evidencia clínica requerida: la parte 1 no añade ninguna regla, cifra ni
  dosis (usa el hallazgo de «Estado basal» del ADR 0054 tal como está). La
  parte 2 exige las guías de «Fuentes» y la aprobación del propietario de cada
  cifra sin consenso
- Fuente de Legacy: `bolus_ai` `main`
  `e48c4ab896751091f323379b17c6211aff793487`, solo lectura: la misma auditoría
  del ADR 0054. Legacy no sugiere nunca cuánto cambiar la basal: su «Estado
  basal» solo dice «Revisa tu basal» y su aviso del check-in pide «revisarlo con
  tu endocrino» (y la web no lo enseña)
- Modificado por: ADR 0123 (2026-12-25), qué noches cuentan tras un cambio de
  zona horaria
- Amplía: ADR 0049 (noches y glucosa al levantarse), ADR 0054 («Estado basal» y
  aviso matinal), ADR 0086 (patrón de aviso local sin dosis)

## Contexto

«Estado basal» (ADR 0054) valora los 3 últimos días: hipoglucemias entre las
00:00 y las 06:00 y la media de la glucosa al levantarse (por encima de 130 o
por debajo de 80 mg/dL). Solo se ve entrando en Basal. El propietario quiere
que le avise y, además, saber si hay una recomendación de cuánto variar la
basal. Usa plumas (sin bomba), basal una vez al día.

## Parte 1: notificación de «Estado basal» (implementada)

1. **Qué dice.** Cuando «Estado basal» encuentra hipoglucemias nocturnas (una
   o varias noches) o la glucosa al levantarse alta o baja, una notificación
   local «Revisa tu basal» con el hallazgo y su evidencia («3 despertares y 1
   noche de Dexcom en los últimos 3 días») y, si se cumple, la línea del aviso
   matinal del ADR 0054. Nunca una dosis ni una cifra de ajuste. Abre Basal.
2. **Mismo hallazgo, ninguna regla nueva.** El hallazgo es el de
   `AssessBasalStatus` y `BasalWakeSignal`, sin cambiar umbrales ni orden.
3. **Una vez por hallazgo (episodio).** Un episodio se abre con un hallazgo
   distinto de «Basal OK» y se cierra con «Basal OK» o «Sin datos». Se avisa al
   abrirse y cuando cambia el hallazgo (de una noche con hipo a varias, de
   media alta a una noche con hipo…); el mismo hallazgo no se repite mientras
   dura. Se anota antes de enseñarse: como mucho una vez.
4. **Día valorado.** Es el de la última noche terminada: antes de las 06:00,
   el de ayer. Así nada cambia durante la noche y la ventana que se mueve a
   medianoche no despierta a nadie. Desde las 06:00 es el mismo estado que
   enseña Basal.
5. **Desconocido no es «sin hallazgo».** Si el registro de basal o las lecturas
   de Dexcom no se pueden leer, no se avisa y el episodio ni se abre ni se
   cierra; la causa va al registro técnico (`basal_status_notice`).
6. **Cuándo se comprueba.** Al anotar la glucosa al levantarse, con cada
   lectura de Dexcom (la primera después de las 06:00 cierra la noche) y al
   abrir Next. Sin alarma ni permisos nuevos.
7. **Guardado.** `basal-status-notice.db` v1: una fila con el hallazgo del
   episodio abierto (código estable) y su instante. No es clínico y no entra en
   la copia local (exclusión declarada en `BackupRegistry`): un teléfono
   restaurado puede repetir una vez un episodio abierto. Estado lo lista con
   los demás avisos y almacenes.
8. Sin interruptor, como el aviso de bolo olvidado (ADR 0086); el canal
   «Estado de la basal» se puede silenciar en Android.

## Parte 2: sugerencia de ajuste de la basal (implementada)

### Fuentes

Revisadas el 2026-12-07. Ninguna da un algoritmo único para DM1; coinciden en
lo cualitativo y discrepan en las cifras.

**Dirigidas a DM1 con plumas:**

- **Osakidetza, Hospital Galdakao-Usansolo**, «¡Me acaban de decir que tengo
  diabetes! Guía para jóvenes y adultos con diabetes tipo 1 y en tratamiento
  intensivo», 2012, cap. 14
  (https://www.euskadi.eus/contenidos/informacion/osk_bagal_hospi_infoutil/eu_def/adjuntos/otras/Diabetes_DM1.pdf).
  Objetivo antes de comer 80–130 mg/dL y al acostarse 100–140. Ayuno por
  encima de 130 durante 3 días: +2 U (por encima de 180: +4 U). Un solo ayuno
  por debajo de 70 con la glucosa al acostarse en objetivo: −2 U (por debajo
  de 50: −4 U). Un cambio cada 3 días, 3–4 U como máximo; resolver las
  hipoglucemias antes de subir.
- **DAFNE** (Hopkinson et al., *Diabetic Medicine* 2015,
  https://eprints.whiterose.ac.uk/id/eprint/86180/): el curso enseña cambios
  de 1–2 U cada 2–3 días hasta el objetivo en ayunas y comprobar la basal a las
  03:00. El manual no es público.
- **NHS Tayside, Diabetes Out There**, «Adjusting insulin», 2014: subir si al
  despertar pasa de 7,0 mmol/L (126 mg/dL) 4 días o más en la semana y no se
  debe a una glucosa alta al acostarse; ½ U con menos de 10 U, 1 U con 10–20 U,
  2 U con más de 20 U; volver a cambiar a los 3 días.
- **Cambridge University Hospitals**, «Testing background insulin when on
  multiple daily injections», v2, 2025: prueba nocturna con cena 4 h antes de
  acostarse; si la glucosa sube o baja más de 1,5 mmol/L (27 mg/dL) entre
  acostarse y despertar, ±10 %. Sin prueba tras una hipo en las 12 h previas,
  alcohol en las 24 h previas o enfermedad.
- **University Hospitals of Leicester**, 2022: ante una hipo nocturna, bajar la
  basal un 20 % al día siguiente sin esperar a un patrón (extracto del
  buscador; la página no se pudo abrir: sin verificar).

**De apoyo (NHS, basal-bolo sin tipo indicado):** Gloucestershire 2022 (±10 %
o 1/2/4 U según dosis, revisar a los 3 días, −10 % con hipo nocturna); UHB
Birmingham 2024 (patrón de 3–4 días, 5 con degludec o glargina U300; bajar de
inmediato con hipo nocturna); Gateshead 2024; Leeds Community Healthcare (±2 U
o 10 %, −20 % con hipo sin explicación, no subir si ha habido hipo).

**Solo DM2, no se usan:** ADA Standards §9 (+2 U cada 3 días hasta el objetivo
en ayunas), INSIGHT, ATLAS, treat-to-target y la hoja de un fabricante.

### Regla candidata

Solo texto: una sugerencia en Basal y en el aviso de la parte 1, que **nunca**
cambia la basal ni rellena el formulario. Interruptor en Ajustes → Cálculo,
apagado por defecto; desmarcado, la parte 1 queda como está. Regla candidata
`guideline-basal-titration-candidate-v1`, `usableForTreatment = false`.

1. **Bajar primero.** Una noche con hipoglucemia (00:00–06:00) o una glucosa
   al levantarse por debajo de 70 mg/dL sugiere bajar, sin esperar a un patrón
   [Osakidetza, Leicester; CUH, UHB y Leeds de apoyo]. Cuánto: decisión 2.
2. **Subir solo con un patrón.** 3 días seguidos con la glucosa al levantarse
   por encima del umbral (decisión 3) [DAFNE, Osakidetza, Tayside], sin ninguna
   hipo nocturna ni ayuno bajo en esos días [Osakidetza, Leeds] y sin que la
   glucosa ya fuera alta al empezar la noche (decisión 4) [Osakidetza, Tayside;
   CUH como cambio nocturno].
3. **Paso de la subida:** decisión 1.
4. **Un cambio cada 3 días como mínimo** [DAFNE, Osakidetza, Tayside]; con
   degludec o glargina U300, decisión 5. Los días cuentan desde el último
   cambio de dosis del registro de basal (regla de «Impacto cambios», ADR 0049).
5. Lo que falte (dosis actual, días sin glucosa al levantarse, noches sin
   leer, tipo de insulina si se elige por insulina) deja la sugerencia sin
   calcular con su causa; nunca se supone.
6. Sin máximo de subidas ni dosis máxima: ninguna fuente de DM1 los da y no se
   inventan.

### Decisiones del propietario

Preguntadas el 2026-12-07; las respuestas van al final de cada punto.


1. **Paso de la subida.** (a) Tabla de Tayside: 1 U con 10–20 U, 2 U con más
   de 20 U (con menos de 10 U, ½ U, que una pluma de unidades enteras no pone);
   (b) 2 U fijas (Osakidetza); (c) 10 % redondeado a la unidad (CUH,
   Gloucestershire). **Respuesta: «2 U fijas».**
2. **Bajada tras una hipo nocturna o un ayuno por debajo de 70.** (a) −2 U
   (Osakidetza); (b) −10 % (CUH, Gloucestershire); (c) −20 % (Leicester, Leeds).
   **Respuesta: «−2 U».**
3. **Umbral de subida.** (a) 130 mg/dL, el de «Estado basal» y Osakidetza;
   (b) 126 mg/dL (7,0 mmol/L, Tayside). **Respuesta: «130 mg/dL».**
4. **Glucosa al empezar la noche.** Next no tiene la glucosa al acostarse. (a)
   Usar la subida nocturna de Dexcom: sugerir subir solo si de 00:00 a 06:00 la
   glucosa sube más de 27 mg/dL (1,5 mmol/L, CUH); (b) no comprobarla y decirlo
   en el texto. **Respuesta: «Mirar la subida nocturna».**
5. **Insulina basal que usas**, para los días de espera: glargina U100 o
   detemir, 3 días; degludec (Tresiba) o glargina U300 (Toujeo), 5 días según
   UHB (3–4 según el prospecto de Tresiba de la FDA). **Respuesta: «Toujeo»**
   (glargina U300): 5 días, la cifra de la única fuente que trata la U300 y la
   más prudente.

## Consecuencias

- La parte 1 no cambia el motor, el bolo, Basal ni lo que se persiste de la
  basal; añade un almacén de avisos y una fila en Estado.
- La parte 2 añade un interruptor al perfil (esquema de contenido 13) y una
  tabla al almacén de avisos (v2); no cambia el motor, el bolo, el formulario
  de Basal ni lo que se persiste de la basal. Ninguna sugerencia aplica un
  cambio: la basal la cambia la persona en su pluma y la anota en Basal.

## Implementación de la parte 2

- Regla: `SuggestBasalAdjustment` y `BasalAdjustmentRules` en
  `shared/basal-log` (`BasalAdjustment.kt`), con las cinco respuestas como
  constantes con su procedencia: +2 U, −2 U, más de 130 mg/dL, 3 días, subida
  nocturna de más de 27 mg/dL y 5 días entre cambios.
- Día valorado: el de la última noche terminada (00:00–06:00), como el aviso
  de la parte 1. La dosis actual es el total del último día con dosis
  (`EvaluateBasalChange.dailyTotals`); el día del cambio, el que encuentra
  «Impacto cambios» o, sin cambio, el primero del registro.
- Bajar: una hipo en la noche del día valorado o una glucosa al levantarse de
  ese día por debajo de 70 mg/dL. Si la dosis cambió ese día o después, la baja
  ya es anterior a la dosis y se dice «Sin cambio sugerido». Una bajada que
  dejaría 0 U o menos no se sugiere.
- Subir: los 3 días que acaban en el día valorado, con glucosa al levantarse
  por encima de 130 mg/dL, sus tres noches leídas, ninguna baja y una subida de
  00:00 a 06:00 de más de 27 mg/dL cada noche, y la dosis en uso desde hace 5
  días contando el del cambio; antes, «todavía no» con el día desde el que se
  podrá. La subida de una noche va de su primera lectura a su última: si no se
  ve el principio o el final (hueco de más de 7 min, el hueco técnico de la
  gráfica), la subida es desconocida y no se sube.
- Ajustes → Cálculo, tarjeta «Basal»: casilla «Sugerir ajuste de la basal»
  (`basal_adjustment_enabled`, 0/1), sin valor por defecto; vacía o de un
  esquema anterior, apagada.
- Basal → «Estado basal»: con la casilla marcada, tarjeta «Ajuste de la
  basal» con la sugerencia o por qué no la hay. Sin botón: no rellena la dosis.
- Aviso: el de la parte 1 lleva delante la sugerencia («Sugerencia: subir la
  basal de 16 U a 18 U») y detrás el hallazgo. La sugerencia tiene su propio
  episodio (`notice_suggestion`, «lower» o «raise»): se avisa al aparecer o
  cambiar de tipo, aunque el hallazgo ya se hubiera dicho; se cierra cuando no
  hay sugerencia y se conserva si no se puede saber (perfil o datos ilegibles).
  `basal-status-notice.db` pasa a v2: un archivo v1 exacto se migra en su
  sitio; uno ajeno o posterior no se toca.

## Pruebas

- `BasalStatusNoticeTest` (módulo): hallazgo nuevo una vez, sin repetirse en el
  episodio, cambio de hallazgo, cierre con «Basal OK» y «Sin datos», códigos.
- `BasalStatusNoticeAppTest` (JVM): día valorado antes y después de las 06:00,
  ventana de lecturas, registro o noches ilegibles sin aviso, texto sin dosis
  ni nombres propios del proyecto.
- `BackupRegistryCoverageTest`, `LocalStatusScreenTest`: almacén nuevo
  excluido de la copia con su motivo y listado en Estado.
- `SqliteBasalStatusNoticeStoreDeviceTest` (Pixel): guardado, reapertura,
  restricciones del esquema, archivo ajeno o posterior y barrera de
  instrumentación.
- Parte 2: `BasalAdjustmentTest` y `BasalNoticeOutcomeTest` (módulo): cifras
  del propietario, subida, bajada por hipo o ayuno bajo, ya cambiada, bajada a
  0, cada motivo de no subir, espera de 5 días y subida nocturna con ambos
  extremos; episodio propio de la sugerencia.
  `ProfileBasalAdjustmentTest`: esquema 13, solo 0 o 1, apagada por defecto.
  `BasalAdjustmentAppTest` (JVM): casilla, lecturas y registro sintéticos,
  día valorado antes de las 06:00, textos y aviso, sin nombres propios.
  `ClinicalProfileBasalAdjustmentDeviceTest` y
  `SqliteBasalStatusNoticeStoreDeviceTest` (Pixel): fila del perfil,
  corrupción, migración v1→v2 y archivo v1 ajeno sin tocar.
