# ADR 0099: informe para la consulta en PDF y CSV

- Estado: **aceptado e implementado el 2026-12-07**
- Fecha: 2026-12-07 (código del 2026-12-06)
- Fase y criterio de aceptación: fase 7 (uso en paralelo); estadísticas de
  glucosa (ADR 0060) y exportación local (ADR 0065)
- Responsables de decisión: el propietario, que al repasar el trabajo sin
  integrar pidió «Súbelo y abre PR». Claude, lo técnico (delegación de
  2026-11-28)
- Evidencia clínica requerida: ninguna regla de dosis. Las cifras son las
  estadísticas que ya enseña «Estadísticas», más dos definiciones publicadas
  (perfil ambulatorio de glucosa y GMI), candidatas y con
  `usableForTreatment = false`
- Nota de numeración: el código se escribió citando un «ADR 0085» que nunca se
  redactó; ese número lo tomó después el bolo máximo. Este ADR lo sustituye y
  el código cita 0099

## Contexto

Para la consulta con el endocrino hace falta llevar en un archivo la glucosa,
la insulina y las comidas de un periodo. «Estadísticas» las enseña en pantalla,
pero no permite sacarlas del móvil.

## Decisión

1. **Dónde.** «Estadísticas» tiene la tarjeta «Informe para la consulta», debajo
   de las cifras. Se elige un periodo y se guarda con el selector de documentos
   del sistema. Next solo escribe el documento que la persona crea ahí: no pide
   permiso de almacenamiento y no envía nada a ningún sitio.
2. **Periodo.** Los últimos 7, 14, 30 o 90 días completos, que acaban ayer
   porque hoy aún no ha terminado, o dos fechas incluidas. Si la última fecha es
   hoy, cuenta hasta el momento de generarlo. Se rechazan las fechas al revés,
   un día futuro y más de 366 días. Estos límites son técnicos (consultas
   acotadas), no clínicos. No hay periodo preseleccionado (decisión pendiente
   D1).
3. **Contenido.**
   - **Glucosa:** las mismas cifras de «Estadísticas» con el rango que declaró
     la persona, lecturas por encima del rango, GMI y perfil por hora del día
     (percentiles 5, 25, 50, 75 y 95).
   - **Insulina:** la rápida por día del registro de dosis y la basal por día
     del registro de basal.
   - **Comidas:** las del registro de comidas del periodo.
4. **Nada se rellena.** Un registro sin leer, ilegible o sin empezar, un día que
   no cubre, una dosis o comida con fecha futura y un nutriente no anotado se
   dicen tal cual, nunca como «0». Las sumas son exactas sobre los textos
   canónicos.
5. **Cálculos de glucosa** (`shared/dexcom-g7-payload`):
   - **Perfil ambulatorio:** percentiles por hora local, Hyndman y Fan tipo 7,
     con centésimas exactas.
   - **GMI:** Bergenstal y cols., 2018, `3,31 + 0,02392 × media en mg/dL`,
     sobre la media exacta.
   - **Porcentajes de lecturas:** la regla de redondeo del tiempo en rango,
     ahora pública.
6. **Formatos.**
   - **CSV:** UTF-8 con BOM, punto y coma, coma decimal, instantes ISO con
     desfase y celdas escapadas.
   - **PDF:** A4, maquetado en una función pura y dibujado con el `PdfDocument`
     de la plataforma.
   - Los dos dicen las mismas cifras con las mismas palabras.
7. **Límites de arquitectura.** `verify.ps1` admite los archivos del informe
   como lectores de la gráfica presentada y de las estadísticas compartidas;
   sus pruebas usan solo gráficas sintéticas.

## Decisiones pendientes del propietario

- **D1.** ¿Con qué periodo empieza el informe, si con alguno, y qué contenido
  definitivo quieres para la consulta? Mientras no lo decidas, no hay ningún
  periodo elegido. Fijarlo es cambiar una línea
  (`ClinicReportPeriods.PRESELECTED`) y su prueba.

## Plataforma iOS

El perfil ambulatorio, el GMI y las estadísticas son comunes. El ensamblado del
informe, el CSV y la maquetación son de la app Android. iOS necesitará su
selector de documentos y su dibujo del PDF a partir de la misma maquetación.

## Pruebas

- `AmbulatoryGlucoseProfileTest`: percentiles, GMI y porcentajes con lecturas
  sintéticas.
- `ClinicReportTest`: periodos y sus rechazos, ningún periodo preseleccionado,
  contenido con registros ausentes, sin empezar, sin cubrir y futuros, y
  tarjeta de «Estadísticas».
- `ClinicReportFilesTest`: CSV (BOM, separadores, coma decimal, escapado) y
  maquetación del PDF.
- No hay prueba de dispositivo propia: el selector de documentos es del
  sistema.
