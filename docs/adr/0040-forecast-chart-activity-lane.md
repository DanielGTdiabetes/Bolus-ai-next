# ADR 0040: gráfica de pronóstico, fase 1 — lo que queda por actuar y marcas de eventos

- Estado: **aceptado e implementado el 2026-12-04** (pruebas JVM del motor y de
  Android; véase «Pruebas»)
- Fecha: 2026-12-04
- Fase y criterio de aceptación: fase 1 de
  [`FORECAST_CHART_PLAN.md`](../FORECAST_CHART_PLAN.md); cobertura parcial de
  LF-015
- Responsables de decisión: el propietario pidió el 2026-12-04 preparar la
  gráfica de pronóstico nueva, sin rehacer la de `bolus_ai` («prepara la
  gráfica de pronóstico, … se decidió hacerla nueva»), lo que acepta las
  decisiones 1 y 2 del §5 del plan. Claude decide lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla nueva. Se reutilizan el IOB
  candidato (ADR 0026/0028) y el COB candidato (ADR 0037), con su validación
  pendiente. El carril es informativo: no entra en ninguna dosis
- Amplía: ADR 0036 (Inicio) y ADR 0037 (COB)
- Aspecto actualizado por el [ADR 0126](0126-december-redesign.md)

## Contexto

La medición del 2026-12-03 (revisión crítica, §7) mostró que la curva de
glucosa de `bolus_ai` falla más que suponer que la glucosa se queda como está,
y que su núcleo sin parches tampoco lo mejora. El plan decidió hacer una
gráfica nueva por fases; la fase 1 no necesita ninguna decisión clínica:
dibujar solo hechos calculados con reglas ya trazadas.

## Decisión

1. **Motor único.** `engine.forecast.CandidateActivityLane.calculate(iob, cob)`
   recibe las mismas peticiones que el IOB y el COB de Inicio, en el mismo
   instante, y devuelve dos series (`LaneSeries.Computed` con puntos cada 5 min
   desde ahora hasta el primer punto exactamente en cero, o `Blocked` con las
   mismas causas estables que el IOB o el COB). Cada punto es el resultado de
   `CandidateIob`/`CandidateCob` en ese instante con las mismas entradas y la
   cobertura ampliada hasta él: la suposición declarada es «si no se anota nada
   más». No hay fórmula, literal clínico ni valor por defecto nuevos. El
   resultado lleva la huella de entrada del IOB y del COB de ese instante y
   `usableForTreatment = false`.
2. **Constantes técnicas, no clínicas.** Paso de 5 min (resolución del dibujo)
   y un tope de 24 h de puntos contra bucles sin fin; una serie que no termine
   dentro de él bloquea con `lane.horizon_exceeded`, nunca se recorta.
3. **Versión del motor sin cambiar.** Ningún cálculo existente cambia de
   salida; el carril lleva su propio identificador `activity-lane-v1`, como el
   COB al añadirse (ADR 0037).
4. **Inicio.** Bajo la gráfica de glucosa, la tarjeta «Lo que queda por actuar»
   con la insulina activa y los hidratos por absorber, cada curva en su color y
   con su propia escala (unidades y gramos no son comparables), y una línea por
   serie: valor de ahora y hora a la que se acaba, «nada» si no queda, o «Sin
   dato» con su causa real. Una serie desconocida no se dibuja ni se muestra
   como cero.
5. **Marcas.** La gráfica de glucosa marca a su hora cada dosis activa y cada
   comida anotadas dentro de su ventana, con su cantidad. Las dosis anuladas no
   se marcan.
6. **Predicción.** La pantalla deja de ser un aviso: enseña la misma gráfica con
   marcas y el carril, y explica por qué no hay línea de glucosa futura.
7. **No se dibuja glucosa futura.** Ni línea de fórmula ni banda: la banda es la
   fase 3 y una fórmula solo se dibujaría tras superar el criterio del §5 del
   plan.

## Alternativas descartadas

- **Reproducir la curva de `bolus_ai`.** Descartada por la medición (§7 de la
  revisión). La paridad visual (decisión 8 del plan) quedó pendiente del
  propietario como diferencia funcional registrada; la aceptó el 2026-12-05
  ([ADR 0068](0068-forecast-what-if-lane.md)).
- **Una función nueva que evalúe la curva directamente.** Duplicaría el bucle
  del IOB; llamar al calculador canónico garantiza la igualdad bit a bit.
- **Añadir la segunda dosis prevista del bolo dual al carril.** No es insulina
  puesta (ADR 0038, decisión 5); entraría solo al anotarse.

## Pruebas

- `shared/bolus-engine/.../forecast/ActivityLaneTest.kt` (9): cada vector de
  IOB (19) y de COB de Legacy empieza la serie bit a bit y cada punto coincide
  bit a bit con el calculador en ese instante; Walsh y lineal se acaban
  exactamente a su hora; un bolo extendido conserva lo no entregado; historial
  sin entradas da un único punto en cero; perfil ausente, ventana insuficiente,
  historial ilegible y dosis futura bloquean con su causa; tope técnico;
  instantes distintos rechazados.
- `android/app/src/test/.../ActivitySummaryTest.kt` (3 nuevas): textos y
  geometría del carril con los mismos valores que Inicio, causas sin cero, y
  nada que actuar sin dibujo.
- `android/app/src/test/.../GlucoseChartBlockTest.kt` (1 nueva): marcas de
  dosis y comidas de la ventana, sin las anuladas ni las de fuera.

## Consecuencias

- LF-015 queda cubierto en parte: se ve lo que queda por actuar y los eventos
  sobre la glucosa real; falta la banda (fase 3), que depende de las
  decisiones 3, 4 y 6 del plan, y el banco de medida (fase 2).
- Reversión: retirar la tarjeta y las marcas del renderizador; el motor no
  persiste nada.
