# ADR 0106: el aro de Inicio es el tiempo en rango de las últimas 24 h

- Estado: **aceptado e implementado el 2026-12-12**
- Fecha: 2026-12-12
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario; Claude lo técnico. Citas literales:
  - «¿qué significa el aro que rodea la flecha?»; «Queda bonito pero la verdad
    es que no aporta nada, también lo pone en texto la validez»; «¿tal vez que
    significara otra cosa?».
  - A la propuesta de tres significados (tiempo en rango de 24 h, insulina que
    queda del último bolo, posición dentro del rango): «Tiempo en rango 24 h».
- Modifica: **ADR 0102** (el aro ya no es la validez de la lectura) y **ADR
  0103** (el aro y su flecha conservan el color de la lectura; cambia lo que
  mide el aro).
- Evidencia clínica requerida: ninguna. La cifra es la de «Estadísticas» (ADR
  0060) para 24 h, con los límites que el usuario declaró allí. No hay rango por
  defecto ni cifra nueva; el motor, los bloqueos y lo que se persiste no cambian.

## Decisión

1. El aro de la tarjeta de glucosa de Inicio se llena con el porcentaje de
   lecturas de Dexcom de las últimas 24 h dentro del rango declarado en
   «Estadísticas» (`ComputeGlucoseStatistics`, la misma regla y las mismas
   lecturas). Debajo, en texto: «78 % en rango» y «24 h», o «24 h con huecos»
   cuando la cobertura del día no es completa (la cifra es sobre las lecturas
   que hay).
2. Sin cifra no se dibuja ningún aro, ni vacío ni lleno: la tarjeta dice la
   causa real («escribe tu rango en Estadísticas», «sin lecturas de Dexcom»,
   lecturas que no se pueden leer con su código, límites guardados que no se
   pueden usar con su código). Mientras se leen las lecturas no se muestra nada.
3. El aro y la flecha de tendencia que lleva dentro toman el color de la
   lectura actual (verde, naranja cerca de los límites, rojo fuera), como antes
   (ADR 0103; el propietario, al verlo en blanco: «¿no debería de seguir el
   color verde, naranja o rojo?»). El color es de la lectura; lo lleno que está
   el aro, del tiempo en rango. Sin lectura actual el aro va en la tinta de la
   tarjeta y sin flecha.
4. La antigüedad y la vigencia de la lectura siguen dichas en texto en la
   tarjeta, como exige «Avisos de política en la interfaz»; solo se quita su
   dibujo.

## Técnica

- `DexcomReadingModel` lee, en la misma pasada y en el mismo instante que la
  lectura actual, una segunda ventana de 24 h (`dayWindowMs`) solo cuando la
  pantalla es Inicio.
- `RangeRingText.of` (texto puro, en `GlucoseStatsBlock.kt`, uno de los archivos que pueden leer las lecturas presentadas) compone la cifra o su causa; `ShareRing`
  (antes `FreshnessRing`) solo dibuja.
- Nada se guarda ni se envía.

## Alternativa iOS

La cifra sale del módulo compartido `shared/dexcom-g7-payload`
(`ComputeGlucoseStatistics`); el cliente iOS dibuja su propio aro con ella.

## Pruebas

- JVM: `GlucoseStatsScreenTest` (misma cifra que «Estadísticas», día con huecos, cada
  causa sin cifra, nada mientras se lee).
