# ADR 0112 — Aprendizaje por plato y revisión de avisos

2026-12-22 · Fases 5, 7 y 8 · Base Next 92078af, ADR 0111.

## Alcance del aprendizaje

El propietario pide usar las comidas repetidas y controlar el crecimiento.
LF-018 y la adenda del ADR 0077 registran la retirada de entradas vacías.
La fuente de contraste es main de bolus_ai, e48c4ab896751091f323379b17c6211aff793487,
resuelto con git ls-remote el 22-12-2026. El inventario y los ADR 0057,
0076 y 0093 distinguen el pronóstico general ya implementado del aprendizaje
por grupos que no se portó. Las celdas históricas por franja y horizonte
carecen de identidad de plato. No se reparten entre recetas ni se duplican.
La nueva serie es local y descriptiva. No modifica la predicción de Inicio,
el bolo, ajustes, auditoría clínica ni alarmas. No se interpreta el desfase
de curvas del ADR 0111 como un dato medido.

En Historial se ofrece Aprendizaje de comidas. Se revisan los registros
efectivos de Next, con sus correcciones y agrupaciones actuales. Se cuentan
aparte los platos únicos y comidas sin identidad. Para los grupos repetidos
se recorren todas las fechas, con independencia del filtro de Historial.
En Bolo y Ver evolución se aplica el mismo cálculo al abrir las curvas.
El resumen se vuelve a crear al consultar. No requiere red, tareas en segundo
plano, copia del sensor ni almacenar un modelo. No se borra ningún original.

- DishHistory ordena por hora de consumo. Excluye horas ambiguas, fechas
  fuera del registro de dosis y casos sin lectura inicial. Toma la última
  lectura hasta el inicio con la tolerancia de la gráfica (ADR 0111).
  Para cada uno de los 72 intervalos de cinco minutos, abierto a izquierda y
  cerrado a derecha, usa la última lectura real. Corta ante intervalo vacío,
  hueco superior al de la gráfica, hora futura, nueva comida o dosis distinta
  de la vinculada y su segunda parte identificable. Conserva el prefijo.
- MealLearning aprende por horizonte la mediana de los cambios en mg/dL
  respecto al inicio. Cuenta enteros distintos y sus frecuencias, acotadas
  por el intervalo de lectura del sensor. Solo usa una tabla de 72 intervalos
  por plato en curso. El lector pagina por semana con margen de la comida,
  y se dibujan como máximo 20 ocasiones simultáneas. Son límites de
  presentación y memoria. El índice y los contadores de platos dependen del
  número de eventos del registro original. No se persisten.
- Desde dos muestras por intervalo (criterio descriptivo del ADR 0111) se
  muestra mediana. Se evalúa cada nueva observación antes de incorporarla.
  Para cada horizonte se compara el error absoluto medio con el de cambio
  cero para las mismas fechas y se indica el tamaño de muestra. La referencia
  morada de una fecha usa solo las anteriores y la lectura inicial de la
  seleccionada. El resumen de todos los casos sí incluye fechas posteriores.
  Si el error aumenta se muestra igualmente. No implica validación clínica.
- Las fechas de captura, los cambios de grupo posteriores, la variación de
  ración, la insulina activa, el horario y la actividad pueden sesgar la
  comparación. No se estiman efectos causales, ajustes de dosis o parámetros
  individuales de absorción. Las dosis y el ejercicio previsto se muestran
  como contexto. No se infiere que un ejercicio se haya realizado.
- Pruebas MealLearningTest y MealEvolutionTest con fechas sintéticas,
  interrupciones, validación cronológica, solapamiento y 1500 repeticiones.

## Avisos de glucosa

Los ADR 0053 y 0098 conservan su política. En Ajustes → Avisos se presentan
importancia, presencia de tono, vibración y excepción de No molestar de los
canales existentes. Los enlaces abren la configuración de Android, que
conserva el control del tono y la vibración. Si la importancia de la
pantalla completa es inferior a alta, se advierte. Se mantiene la lectura de
canUseFullScreenIntent y el enlace de permiso. No se envían avisos de prueba,
se reemplazan canales ni se modifican las preferencias del sistema. El estado
configurado no demuestra entrega, audibilidad o apertura sobre el bloqueo.
Prueba AlertChannelsTest. Para iOS quedan pendientes la vista local de las
series comunes y los permisos y enlaces específicos de notificaciones.
