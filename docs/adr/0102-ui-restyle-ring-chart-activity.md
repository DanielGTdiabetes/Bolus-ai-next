# ADR 0102: rediseño visual, paso 3 (anillo de vigencia, gráfica y actividad con icono)

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07
- Fase: 7. Uso en paralelo
- Responsables de decisión: el propietario (eligió la maqueta y pidió seguir con el paso 3: «Sí, sigue»); Claude lo
  técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor, la vigencia de las lecturas, los
  límites de los avisos, lo que se persiste ni lo que dicen los textos
- Aspecto actualizado por el [ADR 0126](0126-december-redesign.md)

## Contexto

Tercer paso del rediseño (ADR 0100 y 0101). La maqueta tenía la glucosa con un anillo de vigencia, una gráfica con
la franja del rango y el último punto resaltado, y la actividad reciente en filas con icono.

## Decisión

1. **Anillo de vigencia** en la tarjeta de glucosa de Inicio: mientras se enseña el número, un aro dice qué parte de
   la vigencia aprobada de la lectura (`DexcomReadingValidity.MAX_AGE_MS`, 10 minutos, decisión del propietario del
   2026-11-28) le queda; lleno al medirse y vacío al caducar. Si caduca, no hay número ni anillo, como antes. Es
   decorativo: la antigüedad se sigue diciendo en palabras y el lector de pantalla no lee el anillo.
2. **Gráfica de Inicio**:
   - una franja tenue entre los límites con los que ya se colorean los puntos (ADR 0080:
     `PREDICTED_LOW_BELOW_MGDL` y `HIGH_AT_OR_ABOVE_MGDL`), recortada a la escala. **No es un rango objetivo**: Next
     sigue sin uno aprobado para enseñar, y la franja no añade ninguna cifra nueva;
   - el último punto, más grande, con halo y un aro del color de la tarjeta;
   - un punto donde la marca de una dosis o una comida toca la gráfica;
   - la fuente Inter con cifras de ancho fijo en etiquetas y marcas.
3. **Actividad reciente** de Inicio: una fila por anotación con su icono (pluma para la dosis, cubiertos para la
   comida, en los colores de la insulina y los hidratos), lo anotado y debajo la hora. La línea completa de antes es
   lo que dice el lector de pantalla y sigue en `HomeSummary.recent`.

## Consecuencias

- `CurrentGlucoseView` gana `remaining`; `GlucoseChartPlot` gana `band`; `HomeSummary` gana `recentRows`. Todo se
  compone en las piezas puras ya existentes y tiene prueba unitaria.
- Las etiquetas de prueba no cambian: `home:recent:N` está ahora en la línea de lo anotado.
