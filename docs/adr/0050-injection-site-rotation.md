# ADR 0050: puntos de inyección y rotación

- Estado: **aceptado e implementado el 2026-12-04** (pruebas de módulo con
  vectores de Legacy, JVM y de dispositivo; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: cobertura funcional de LF-020 (rotación de
  puntos de inyección) y de su uso desde el bot de Telegram (LF-026)
- Responsables de decisión: Claude para lo técnico (delegación del propietario
  de 2026-11-28; cobertura funcional exigida el 2026-10-12). Posición de los
  puntos en el muslo: propietario, 2026-12-04 («me inyecto en el lateral del
  muslo»)
- Evidencia clínica requerida: ninguna. El punto es una nota de dónde fue la
  aguja; no cambia ninguna dosis ni entra en ningún cálculo
- Sigue el patrón de: ADR 0028/0046 (registros locales de solo anexado) y
  ADR 0034 (formularios con un único «Guardar»)

## Contexto

`bolus_ai` propone el siguiente punto de inyección para la rápida (abdomen) y
la basal (muslos y glúteos), lo anota al guardar un bolo o una basal, y deja
corregir el último en «Mapa corporal». En Next `Destination.BODY_MAP` era un
aviso pendiente y ni Bolo ni Basal anotaban el punto.

## Auditoría de Legacy

Solo lectura, `main` `e48c4ab896751091f323379b17c6211aff793487` (resuelto con
`git ls-remote` el 2026-12-04). Nada se ejecutó contra Legacy; los vectores se
capturaron ejecutando la función pura sobre una copia desconectada.

- `backend/app/services/injection_sites.py`: `ZONES`; rápida = seis zonas de
  abdomen (`abd_l_top/mid/bot`, `abd_r_top/mid/bot`) con tres puntos cada una;
  basal = `leg_left`, `leg_right`, `glute_left`, `glute_right` con un punto.
  `_calc_next`: punto + 1 dentro de la zona; si no, primer punto de la zona
  siguiente, con vuelta al principio; un último desconocido o ausente propone el
  primer punto de la primera zona. `_get_site_from_id`: «Zona - Punto N» si la
  zona tiene más de un punto.
- `backend/app/services/async_injection_manager.py` y `api/injection.py`: una
  fila por usuario y tipo con el último punto (`source` manual/auto), sin
  historial; `/manual` marca el último, `/rotate` avanza.
- Web: `InjectionSiteSelector.jsx` (preselecciona el recomendado), 
  `useBolusCalculator.js` y `BasalPage.jsx` guardan el punto solo si la dosis
  es mayor que cero, `BodyMapPage.jsx` pide «¿Marcar este punto como el ÚLTIMO
  utilizado?». Bot: `service.py` rota al aceptar un bolo y al confirmar una
  basal.
- Imágenes: `frontend/public/body_abdomen.png` y `body_legs.png` (682×1024),
  mostradas como el cuadrado central (`objectFit: cover` en 300×300) con los
  puntos en un `viewBox` 0–100.

## Decisión

1. **Módulo compartido `shared/injection-sites`** (KMP, Android e iOS): zonas,
   identificadores, etiquetas y rotación de Legacy, verificados con 26 vectores
   capturados (`capture_injection_rotation_vectors.py`, registrado en
   `verify_legacy_vectors.py`). Registro de solo anexado: cada evento es el
   punto de una dosis (con el id de la dosis, a lo sumo uno por dosis) o una
   marca del mapa. El último es el último anotado; el historial se conserva,
   cosa que Legacy no hacía.
2. **Sin valor por defecto inventado.** Con historial vacío se propone el primer
   punto, como Legacy. Si el historial no se puede leer, no hay sugerencia y la
   dosis no anota punto salvo que el usuario elija uno.
3. **Bolo y Basal**: una fila plegable «Punto de inyección» antes de guardar,
   con la sugerencia, otro punto o «Sin anotar punto». El punto se anota después
   de guardar la dosis, con id derivado de la dosis (un reintento es repetición);
   si falla, la dosis queda guardada y se ve el motivo.
4. **Mapa corporal**: último, siguiente sugerido, historial (10 por tipo) y
   corrección del último con un «Guardar». Imágenes de Legacy a resolución
   completa con filtrado y puntos vectoriales con sus colores (rojo último,
   verde sugerido, azul elegido); tocar un punto lo elige y los botones siguen
   como alternativa accesible.
5. **Posición de los puntos** (presentación, no regla): se conservan ids, orden
   y lados de Legacy. El abdomen va entre las costillas y la cintura, con los
   puntos interiores lejos del ombligo (en Legacy la fila de arriba caía sobre
   las costillas); los glúteos, en el cuadrante superior externo; los muslos,
   en el lateral a la altura de Legacy, como pidió el propietario, un poco
   hacia dentro del contorno para que el punto quede entero sobre la piel.
6. Base `injection-sites.db` v1 con disparadores que impiden UPDATE y DELETE,
   esquema comprobado al abrir y barrera de instrumentación.

## No portado

- La fila única sin historial de Legacy (sustituida por el registro).
- La rotación automática del bot sin elegir punto: en Next el punto lo confirma
  quien guarda la dosis.

## Pruebas

`InjectionSitesTest` y vectores de Legacy; `RotationSuppliesReminderTest`
(textos, sugerencia, geometría del mapa); `SqliteInjectionSiteLogDeviceTest`;
`RotationSuppliesDeviceTest` (toque sobre el punto dibujado, «Guardar», punto y
aguja con la basal).
