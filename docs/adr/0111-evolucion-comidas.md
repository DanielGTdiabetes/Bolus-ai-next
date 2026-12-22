# ADR 0111 — Evolución y comparación de comidas

2026-12-22 · Android · Análisis retrospectivo local para las fases 7 y 8.

El propietario pide ver el desfase entre los máximos estimados de absorción y
actividad y comparar sus platos semanales. La base de Next es f2f41f4. No
cambia ninguna regla de dosis, perfil, huella de cálculo, alarma o escritura
externa. Las intensidades son descriptivas y tienen usableForTreatment=false.

## Lectura y presentación

Desde Inicio → Ver todo → Historial → Ver evolución, la hora anotada de la
comida marca el cero. Se ven los 30 minutos anteriores y hasta 4 o 6 horas
después. El diálogo toma una instantánea al abrirse. Para refrescar, cerrar y
abrir. Se reconstruye desde los registros efectivos, incluidas las correcciones,
sin duplicar los datos del sensor. Un borrado o pérdida de datos de origen
también afecta a esta vista. La hora se muestra en la zona actual del móvil.

- La serie de glucosa procede de PresentGlucoseChart y conserva su filtro y
  distancia máxima entre puntos. Para inicio, 2, 4 y 6 h aparece la última
  lectura hasta el instante dentro de esa distancia, con su hora. En cada
  ventana se muestra el primer máximo observado desde la comida.
- MealRates reutiliza la validación del IOB y COB, la actividad de InsulinCurves
  y la tasa de CobCurves de los ADR 0071, 0095 y 0097. Se aplica el perfil
  actual como simulación retrospectiva. No reconstruye los ajustes antiguos.
  Se suma la actividad de las rápidas registradas que se solapan con el tramo,
  incluso si pertenecen a otra comida. Solo se dibuja la absorción de la
  comida seleccionada. No se supone un bolo por proximidad.
- Muestreo gráfico por minuto hasta el instante de apertura. Cada intensidad
  se divide por su máximo visible. Solo se compara el tiempo entre máximos
  positivos únicos interiores. No se equiparan magnitudes, ni se afirma
  causalidad, idoneidad del bolo o que no vaya a haber otro máximo.
  El modelo lineal carece de pico. Explorar el modelo por composición
  solo cambia el diálogo y requiere los nutrientes del ADR 0095.
- Se muestran las dosis, las partes de planes duales identificables y otras
  comidas. Una rápida sin hidratos se identifica por el dato del cálculo.
  El ejercicio previsto es una anotación del plan en el momento del cálculo,
  sin evidencia de que se realizara ni de su hora real.

## Coincidencias

Bolo ofrece curvas al elegir una comida vigente. Se usan nombres normalizados
o, en MyFitnessPal, alimentos y cantidades de la revisión exacta enlazada.
Si se pierde esa revisión no se toma la posterior. La igualdad de los cuatro
nutrientes conocidos se ofrece aparte para revisión manual. El nombre no
garantiza identidad de receta o ración. Los grupos personales prevalecen
sobre el nombre, se asocian al evento y solo viven en preferencias privadas
del móvil (meal_groups_v1, excluidas de la copia). Se eliminan guardando
el nombre vacío. Una corrección crea un evento distinto y requiere reagruparlo.
La implementación iOS queda pendiente de una vista y almacenamiento de
etiquetas nativos. Las tasas son del motor común.

Se superponen series medidas. Para la estadística solo entran ventanas
finalizadas con cobertura de principio a fin según GAP_THRESHOLD_MS. En cada
intervalo de cinco minutos se toma la última observación de cada ocasión.
Se representan mediana y rango cuando concurren al menos dos ocasiones.
El cambio hasta el máximo requiere además lectura inicial. No se detectan
segundas subidas automáticamente, pues falta una definición validada.

## Verificación

MealEvolutionTest y MealRatesTest cubren huecos, futuro, agregación, nombres y etiquetas,
revisión y ración importadas, prebolo, dos dosis y ausencia de curva.
En el Pixel se verificaron la firma, la instalación sobre la anterior,
la apertura desde Historial, ambos máximos estimados, el cambio a seis
horas y la superposición de coincidencias con estadísticas. Sin crear
eventos de prueba. La versión de dispositivo también conserva la política
de recepción de 12960b7 y los cambios locales previos del emisor Dexcom.
Se mantiene la APK anterior para reversión mediante instalación sobre la
actual. No se migran bases de datos.
