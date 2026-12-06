# ADR 0081: las listas que crecen con el uso muestran pocas y el resto se busca

- Estado: **aceptado e implementado el 2026-12-06**
- Fecha: 2026-12-06
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario («Me preocupan todos los historiales
  que tiene la app: ¿va haciendo una pila sin fin? No quiero que sea un listado
  sin fin; con que muestres unos pocos y el resto se pueda buscar,
  suficiente»); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo cambia qué se dibuja; no cambia el
  motor, sus reglas, los bloqueos, los totales ni lo que se persiste
- Fuente de Legacy: ninguna
- Modifica: las páginas de 50 anotaciones de Historial (ADR 0036, decisión 3) y
  las de 30 del historial de basal (ADR 0046), que se leen con esta decisión

## Contexto

Historial, el historial de basal, «Comidas guardadas» (cada comida leída de
MyFitnessPal y cada estimación de foto añaden una) y las sugerencias de ISF
resueltas crecen con cada uso. Historial listaba todo lo anotado, página a
página con «Ver más antiguas», también en «Últimos 7 días»; Comidas y Mis
platos dibujaban todas las tarjetas.

## Decisión

1. Una constante técnica compartida, `RecentList.SIZE = 10`, fija cuántas
   entradas muestra por defecto una lista que crece con el uso. Es un tamaño de
   presentación, no una ventana clínica.
2. **Historial.** «Últimos 7 días» conserva el total de la semana y los totales
   por día (que cuentan también lo no listado), pero lista solo las 10
   anotaciones más recientes y no ofrece «Ver más antiguas»: dice cuántas se
   muestran de cuántas y «Para ver otras, elige fechas.». «Elegir fechas» +
   «Buscar» es la búsqueda: lista las de ese periodo de 10 en 10 con «Ver más
   antiguas».
3. **Basal.** El historial de basal lista las 10 dosis más recientes, sin
   «Ver más antiguas». «Más recientes» / «Elegir fechas» y «Buscar», con las
   mismas fechas y validación que Historial (`HistoryEditing.dates`), buscan por
   el día al que cuenta cada dosis y listan el resultado de 10 en 10. La
   búsqueda aparece cuando el registro tiene más de 10 anotaciones.
4. **Comidas guardadas y Mis platos.** La lectura del almacén devuelve las
   comidas de la última guardada a la primera (`ORDER BY rowid DESC`: cada
   guardado añade una fila; solo cambia el orden de lectura). La lista dibuja
   las 10 primeras y dice cuántas hay. Cuando hay más de 10 (o una búsqueda
   activa) aparece «Buscar por nombre» + «Buscar», que encuentra
   las demás por su nombre, sin distinguir mayúsculas ni acentos, de 10 en 10
   con «Ver más»; «Más recientes» quita la búsqueda. Salir de la pantalla
   olvida la búsqueda.
5. **Sugerencias de ISF.** «Resueltas (N)» sigue contando todas, pero lista las
   10 decididas más recientemente y dice cuántas se muestran.
6. Ya acotadas, sin cambios: lugares de inyección (10 por tipo), ejecuciones de
   «Comprobar ISF» (se guardan 5), actividad reciente de Inicio (3), registro de
   diagnóstico (podado por origen) y eventos del resumen de la noche.

## Consecuencias

- Nada se borra ni se deja de contar: totales, sumas por día, auditoría,
  registros y copias de seguridad no cambian. Una anotación antigua sigue
  pudiéndose ver, editar y anular desde su búsqueda.
- La edición en el sitio sigue igual; solo se puede editar lo que está a la
  vista, como antes con las páginas.
- Pruebas JVM: `HistoryEditingTest` (10 más recientes, totales por día
  completos, búsqueda por fechas paginada), `BasalScreenTest` (10 más recientes
  y búsqueda por fechas), `MealListingTest` (10 primeras y búsqueda por nombre)
  e `IsfSuggestionsTest` (10 resueltas). Prueba de dispositivo
  `SqliteMealRepositoryDeviceTest.mealsAreReadLastSavedFirst` (orden de
  lectura).
