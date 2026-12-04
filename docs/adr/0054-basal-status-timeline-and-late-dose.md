# ADR 0054: «Estado basal», historial de 14 días, aviso matinal y calculadora de retraso

- Estado: **aceptado e implementado el 2026-12-04** (pruebas del módulo, JVM y
  de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: lo que faltaba de LF-016 (basal) respecto a
  `bolus_ai`
- Responsables de decisión: el propietario, que el 2026-12-04 respondió en una
  tanda: corregir los cuatro defectos descritos abajo; llevar la calculadora de
  retraso del bot; presentarla con «Usar esta dosis»; no portar la «Basal
  activa». Claude, lo técnico
- Evidencia clínica requerida: ninguna nueva. Las reglas son las candidatas
  observadas en Legacy, con sus literales tal como están allí; validación
  pendiente y sin autoridad de tratamiento
- Amplía: ADR 0046 (registro local de basal) y ADR 0049 (check-in, noches e
  «Impacto cambios»)
- Numeración: los ADR 0050 a 0052 son de la entrega de rotación, recordatorio
  y suministros, y el 0053 queda para las alertas de glucosa, ambas en curso en
  otras ramas el mismo día

## Contexto

Tras los ADR 0046 y 0049 faltaban de la pantalla «Asistente basal» de
`bolus_ai` el aviso del check-in, «Estado basal», el historial de 14 días con
despertar y noche, la «Basal activa» y la calculadora de retraso.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-04; el mismo de los ADR 0046 y 0049). Copia temporal
con el push deshabilitado.

1. **Historial** (`basal_engine.py::get_timeline_service`, 14 días). Una fila
   por día, desde hoy hacia atrás: la suma de las dosis del día, la glucosa del
   check-in y el resumen nocturno (hipo, mínima y lecturas por debajo de 70).
   Sin dato, `null` (y `0` en el número de lecturas bajas).
2. **Contadores (defecto).** `data_quality` cuenta las filas con fecha
   `>= hoy − días`: un día más que las filas que devuelve, y también los días
   futuros. La web no los muestra.
3. **«Estado basal»** (`get_advice_service`, 3 días). Sobre las filas del
   historial:
   - confianza alta con 3 o más despertares y 2 o más noches; media con al
     menos 1 y 1; baja en otro caso;
   - con 2 o más noches con hipo, «hipoglucemias nocturnas detectadas en N
     noches»; con 1, «detectada hipoglucemia nocturna»;
   - si no hay hipos y hay 2 o más despertares: media por encima de 130,
     «glucosa en ayunas alta»; por debajo de 80, «baja»;
   - en otro caso, «Basal OK».
4. **Sin datos (defecto).** Sin ningún despertar ni noche, el resultado es
   «Basal OK» con confianza baja.
5. **Noche sin terminar (defecto).** El resumen nocturno de hoy se puede
   escribir antes de las 06:00 (escaneo manual) y cuenta como noche.
6. **Aviso del check-in** (`api/basal.py::create_checkin`). Tras guardar, lee
   los 7 últimos check-ins (`list_checkins`, por fecha descendente y sin filtro
   de fechas), toma los 3 primeros y, si los 3 superan `TARGET + THRESHOLD`
   (110 + 20), devuelve «BG matinal elevada en los últimos 3 registros.
   Considera revisarlo con tu endocrino.». **Defecto:** los tres registros
   pueden ser de días no seguidos o de hace semanas. La web no muestra el
   aviso: descarta la respuesta del check-in.
7. **«Basal activa»** (`GET /basal/active`). Resto lineal de la última dosis en
   24 h desde `created_at`. Ninguna pantalla lo usa (`getBasalActive` no tiene
   llamadas; lo dice también el `AUDIT_REPORT_V2.md` de Legacy); la misma
   cuenta está repetida en `api/ml_features.py` y `ml_training_pipeline.py`.
8. **Calculadora de retraso: dos reglas distintas.**
   - Bot (`basal_engine.py::calculate_late_basal`, usada en `bot/service.py`
     al pulsar «Registrar» en el recordatorio): sin cambio hasta 2 h; después
     `0,05 × (retraso − 2)` de reducción, como máximo `0,5`; `round()` a
     unidades enteras (empates al par). El retraso es `ahora − hora del
     recordatorio de hoy` si es positivo; antes de esa hora, y por tanto
     también pasada la medianoche, el retraso vale 0. Solo se muestra con más
     de 1 h.
   - Web (`BasalPage.jsx::calculateLateDose`): hasta 0,5 h, dosis completa;
     más de 12 h, aconseja saltar la dosis; entre medias, dosis × (24 −
     retraso)/24 redondeada a 0,5 U. Valores iniciales 22:00 y 16 U.
   - Ejemplo: 16 U con 6 h de retraso son 13 U en el bot y 12 U en la web.
9. **Presentación de «Estado basal» en la web.** El icono de aviso busca
   «alza» o «baja» en el mensaje, así que «glucosa en ayunas alta» sale con el
   icono neutro; es un defecto de presentación sin efecto en Next.

## Decisión

1. **Reglas de Legacy en el módulo común.** `shared/basal-log`
   (`BasalStatus.kt`) contiene `BasalTimelines`, `AssessBasalStatus`,
   `BasalWakeSignal` y `BasalLateDoses`, puros y deterministas.
   `BasalStatusRules` recoge los literales con su procedencia, `RULE_VERSION`
   y el estado `candidate_rule_not_treatment_authority`. Las cuentas se hacen
   en coma flotante binaria y en el orden de Legacy.
2. **Cuatro diferencias, por decisión del propietario:**
   1. sin ningún despertar ni noche en los 3 días, el estado es «Sin datos»,
      no «Basal OK»;
   2. los contadores cuentan los mismos días que las filas;
   3. el aviso matinal exige la glucosa al levantarse de hoy y de los dos días
      anteriores, las tres por encima de 130;
   4. solo cuentan las noches que han terminado (como en el ADR 0049).

   Todo lo demás es igual que en Legacy, y los vectores lo comprueban.
3. **Noches y despertares locales.** Como en el ADR 0049: los despertares son
   los check-ins del registro y las noches salen del registro Dexcom local, de
   00:00 a 06:00 de la zona del móvil. Se leen una vez al entrar en Basal y de
   nuevo si cambia el día o pasan las 06:00.
4. **Fail closed.**
   - Si el registro Dexcom no se puede leer, no hay estado: se muestra la
     causa. En el historial cada noche dice «no leída» y el contador de noches
     «sin leer».
   - Una noche sin lecturas o sin terminar se dice así; nunca «OK».
   - Si el registro de basal no se puede leer, no hay estado, aviso ni
     historial de 14 días.
   - Un día sin dosis dice «sin basal»; nunca `0 U`.
5. **Calculadora de retraso: la del bot**, por decisión del propietario.
   - Se abre con «¿Llegas tarde? Calcular ajuste», bajo «Anotar basal».
   - La hora y la dosis habituales se escriben: no hay valores iniciales (los
     22:00 y 16 U de la web no se copian).
   - El retraso se cuenta desde la hora habitual del mismo día. Antes de esa
     hora, también pasada la medianoche, Legacy da la dosis completa; Next no
     calcula nada y lo dice, porque el retraso no se conoce.
   - «Usar esta dosis» copia el resultado al campo de dosis de «Anotar basal»,
     como la web de Legacy. No guarda nada: anotar sigue siendo una nota local
     con su «Guardar». Un resultado de 0 U se muestra, pero no se puede usar.
   - La regla de la web queda inventariada como variante no portada.
6. **«Basal activa»: no se porta**, por decisión del propietario. No hay caso
   de uso visible que perder y no debe confundirse con el IOB del bolo.
7. **Pantalla.** El orden es: lectura actual, «Anotar basal», calculadora de
   retraso, «Glucosa al levantarme», «Estado basal» (con el aviso matinal),
   gráfica de 24 h, «Impacto cambios», «Historial (14 días)» e «Historial de
   basal». El aviso se muestra en «Estado basal» mientras se cumple, no solo al
   guardar el check-in.
8. **Sin persistencia nueva.** Nada de esto se guarda: se calcula al dibujar.
   `basal-doses.db` sigue en v2.
9. Nada de esto entra en el IOB, la predicción ni el bolo. No se sincroniza ni
   se envía a Legacy, Dexcom o Nightscout. `bolus_ai` conserva la autoridad de
   tratamiento.

## Usos remotos relacionados (solo inventario)

- Recordatorio de basal y registro desde el bot: LF-026, ADR 0051.
- Zona de inyección de la basal: LF-020, ADR 0050.
- Evento `LONG_ACTING` a Dexcom
  (`api/integrations.py::_dexcom_event_from_basal`): LF-031, sin emitir.

## Pruebas

- **Vectores de Legacy.** `scripts/legacy-vectors/capture_basal_status_vectors.py`
  ejecuta `get_timeline_service`, `get_advice_service` y
  `calculate_late_basal` con la sesión falsa en memoria y una fecha de hoy
  fija, y `create_checkin` sobre la rama en memoria del propio `basal_repo.py`
  de Legacy. Genera `BasalStatusLegacyVectors.kt` (20 casos de historial y
  estado, 23 de retraso y 11 del aviso), y `verify_legacy_vectors.py` lo
  reproduce en `verify.ps1`.
- **Módulo** (`BasalStatusTest`):
  - filas del historial iguales a las de Legacy;
  - contadores iguales salvo con datos fuera de las filas (diferencia 2);
  - estado igual siempre que hay datos, y «Sin datos» donde Legacy dice
    «Basal OK» (diferencia 1);
  - umbral del aviso igual, y aviso solo con tres días seguidos hasta hoy
    (diferencia 3);
  - dosis con retraso igual en los 23 casos, y retraso desde la hora habitual
    del mismo día;
  - una noche no leída no es una noche sin hipo.
- **JVM** (`BasalStatusScreenTest`):
  - noches de los 14 días, solo terminadas, y relectura solo al cambiar el día
    o acabar la noche;
  - textos del estado y de «Sin datos»;
  - causa visible sin noches o sin registro;
  - aviso con hoy y los dos días anteriores;
  - filas del historial con el estado real de cada dato;
  - formulario de retraso sin valores iniciales, rechazos y resultado.
- **Dispositivo** (`BasalStatusDeviceTest`, añadida a `-e class` de
  `scripts/verify.ps1`):
  - estado, aviso, contadores, filas y orden de la pantalla;
  - calculadora: rechazo, resultado, «Usar esta dosis» rellena el formulario
    sin guardar nada, y sin resultado antes de la hora habitual;
  - sin registro Dexcom, la causa y «noche no leída».
