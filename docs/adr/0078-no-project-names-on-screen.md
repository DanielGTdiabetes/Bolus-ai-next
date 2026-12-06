# ADR 0078: los textos de la app no nombran bolus_ai, Legacy ni Hermes

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario («En el menú de resumen de la
  noche, elimina la referencia a bolus_ai; en general debe de desaparecer toda
  referencia a bolus_ai: si la app la utilizara otra persona no se sabe de qué
  le estás hablando»); Claude lo técnico
- Evidencia clínica requerida: ninguna. No cambia el motor, sus reglas, los
  bloqueos ni lo que se persiste
- Fuente de Legacy: ninguna nueva
- Modifica: los textos de pantalla que fijaban ADR anteriores nombrando
  `bolus_ai` o Legacy (entre otros, la nota local de dosis del ADR 0036, las
  ayudas de Basal del ADR 0046, Estadísticas del ADR 0060, Resumen de la noche
  del ADR 0061 y Autosens del ADR 0072), que se leen con esta decisión

## Contexto

Muchas ayudas explicaban una función por comparación («como bolus_ai», «regla
del bot de bolus_ai», «como /stats») o decían adónde no llegaba un dato («no
llega a bolus_ai», «ni a Hermes o Telegram»). Para quien no conoce esos nombres
no dicen nada, y la comparación no describe qué hace la pantalla.

## Decisión

1. Ningún texto de la app (pantallas, ayudas, avisos, notificaciones) nombra
   `bolus_ai`, «Legacy» ni «Hermes». La ayuda dice qué hace Next.
2. Se conserva el dato que el texto daba:
   - «no se sincroniza ni llega a bolus_ai» pasa a «no se sincroniza con
     ninguna otra app» (dosis, basal); «no se envía nada a bolus_ai ni a
     Telegram» pasa a «no se envía nada a ningún servicio»;
   - la doble lectura del diario de MyFitnessPal se avisa como «si otra app o
     servicio lee también tu diario al salir»;
   - «Uso en paralelo» (Estado, sin la pantalla compuesta) pasa a «Sin
     escritura externa»: Next no escribe en Dexcom ni en Nightscout;
   - Autosens: «se rellenan los valores de partida (0,7, 1,2 y 180 min)»; su
     procedencia sigue en el ADR 0072;
   - el desglose del bolo dice «ref. <SHA>» donde decía «Legacy <SHA>», «Parada
     por glucosa baja» y «Reglas no aplicadas»;
   - «lo que suele pasar» habla de «datos importados» donde ponía el origen de
     la siembra.
3. Diagnóstico sigue enseñando, como dato, el origen que declara el archivo de
   siembra importado («Siembra: <origen> (<id>)…»): es contenido del archivo,
   no un texto de la app, y es su trazabilidad.
4. `verify.ps1` falla si un literal de `android/app/src/main/java` o un texto
   de `res/values` nombra `bolus_ai`, `Legacy` o `Hermes`.

## Consecuencias

- Solo presentación. Código, comentarios, documentación, nombres de campos
  (`legacySha`), códigos estables y lo persistido no cambian.
- No cambia la autoridad de tratamiento ni quién escribe en Dexcom y
  Nightscout durante el uso en paralelo (AGENTS §3).
- La frase «bolus_ai calcula siempre en automática» de la estrategia de grasa
  y proteína desaparece de la ayuda; la paridad sigue documentada en su ADR.
- iOS: mismos textos.
- Pruebas: `ForecastBandBlockTest` y `ForecastBandDeviceTest` (los textos de
  «datos importados»); la guarda de `verify.ps1` para el resto.
