# ADR 0125: «Calculadora de emergencia»

- Estado: **aceptado e implementado el 2026-12-25**
- Fecha: 2026-12-25
- Responsables de decisión: el propietario («He visto que nos falta la función de la calculadora manual o de
  emergencias»); Claude lo técnico
- Cubre: LF-008
- Fuente Legacy: `DanielGTdiabetes/bolus_ai` en `e48c4ab896751091f323379b17c6211aff793487`,
  `frontend/src/pages/ManualCalculatorPage.jsx`, `frontend/src/lib/manualBolusCore.js::calculateManualBolus` y
  `frontend/tests/manualBolusCore.test.js`

## Contexto

Menú → «Calculadora de emergencia» existía en Next, pero solo decía que no estaba disponible. En `bolus_ai` calcula un
bolo con números escritos a mano, sin red, sensor ni registros. Bolo ya funciona sin conexión; esta pantalla sirve cuando
lo que falla son los ajustes o los registros del móvil.

## Decisión

1. Se escriben glucosa, hidratos nuevos e IOB; ratio, ISF, objetivo, bolo máximo y redondeo salen de los ajustes en uso
   a esa hora y se pueden cambiar solo para ese cálculo. Sin ajustes utilizables, todo se escribe. El resultado cambia
   al escribir, sin botón, como en `bolus_ai`.
2. No hay una fórmula nueva: `EmergencyCalculation` escribe esos números como petición del motor único. Fibra, grasa,
   proteína, ejercicio, Autosens, redondeo por la flecha y modos enfermo y alcohol van declarados apagados, y la
   pantalla lo dice.
3. Todos los campos son obligatorios. El IOB en blanco nunca es `0`.
4. Los intervalos admitidos de cada campo son los de `MANUAL_BOLUS_LIMITS`.
5. La glucosa vale 10 minutos (ADR 0082). Al caducar se borran también hidratos e IOB: son del mismo momento.
6. Por debajo de 70 mg/dL el total es 0 y se enseña la guía del ADR 0087 con «He tomado hidratos» (ADR 0113). Más de
   12 U lleva un aviso para comprobar lo escrito (cifra del ADR 0088).
7. Nada se guarda, se anota ni se envía.

## Diferencias declaradas con `bolus_ai`

- No se proponen 15 U de bolo máximo ni 0,05 U de redondeo cuando faltan: se escriben.
- Se piden también corrección máxima e IOB máximo, que el motor aplica en Bolo y aquella calculadora no tenía; con ellos
  el total puede ser menor.
- El bolo máximo baja al múltiplo del redondeo (ADR 0085) y un empate exacto se redondea al par, como en Bolo.
- Un ISF de 5 justo pasa el intervalo, pero el motor lo rechaza con su causa.
- No hay selector de desayuno, comida o cena: se usa el tramo de la hora actual y los valores se pueden cambiar.

Las reglas siguen siendo candidatas (`usableForTreatment = false`). No concede autoridad de tratamiento. iOS usa el mismo
motor; solo cambia la pantalla.

## Pruebas

`EmergencyCalculationTest` (los casos de la prueba de `bolus_ai`, campos en blanco, límites, caducidad, propuesta de los
ajustes) y `EmergencyDeviceTest` (pantalla, sin datos reales).
