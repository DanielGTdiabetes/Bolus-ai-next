# Cierre de la fase 8 (enlace MyFitnessPal) — 2026-11-29

ADR 0032 y ADR 0035. Con el propietario presente, en el Pixel 10 Pro Fold
(Android 17). Legacy `main` `e48c4ab896751091f323379b17c6211aff793487`,
resuelto ese día: no se modificó ni recibió nada de Next. Ningún alimento,
valor, usuario, cookie ni identificador real entra en el repositorio.

Permisos que dio el propietario ese día, uno a uno: ejecutar el guion de solo
estructura sobre el diario abierto en Next; ejecutar la misma lectura de
estructura en su Chrome del ordenador sobre el diario en español; leer en solo
lectura el log del sincronizador de Hermes en el EVO-X2; y hacer las pruebas en
el Pixel.

## 1. Página real saneada

**Cómo se obtuvo.** `scripts/mfp/diary-structure.js`, evaluado una sola vez en
la página del diario que la sesión de Next ya tenía cargada tras «Leer el
diario». El canal es el de depuración que Android da a los `WebView` de una
versión de depuración (`scripts/mfp/read-diary-structure.mjs`, por `adb`), con
una única orden, `Runtime.evaluate`. El guion solo lee el DOM y devuelve la
forma de la tabla del diario:

- etiquetas, y los valores de `class`, `id`, `type`, `name`, `colspan` y
  `rowspan` con cada cifra cambiada por `9`;
- de cualquier otro atributo, solo su nombre: ninguna dirección, identificador
  ni token;
- el texto de las filas con `class` (cabeceras, totales, rótulos de la
  plantilla) con las cifras cambiadas por `9`; el de las filas de alimentos, con
  cada letra cambiada por `a` y cada cifra por `9`;
- nada de `script`, `style` ni comentarios, y de la dirección solo tres hechos
  (es la ruta del diario, prefijo de idioma, lleva `date=`).

No se pidieron cookies, almacenamiento ni tráfico, y no se navegó. La captura
enmascarada se quedó fuera del repositorio: conserva la longitud de las
palabras de los nombres de alimentos.

**El fixture.**
`android/app/src/androidTest/assets/mfp/diary-real-structure-2026-11-29.html`:
la estructura capturada con contenido sintético escrito a mano con la misma
forma (alimentos, todos los números, usuario del título, el día `2015-11-29` y
las cifras dentro de `class` e `id`). Comprobación hecha una vez, fuera del
repositorio: el mismo guion de estructura aplicado al fixture devuelve,
carácter a carácter, lo mismo que devolvió la página real (salvo la línea de la
ruta, porque el fixture se abrió como fichero).

`android/app/src/test/resources/mfp/diary-real-structure-2026-11-29.extract.txt`
es lo que responde el guion de extracción de Next (`MfpExtraction.SCRIPT`) para
ese fixture, generado en un Chrome sin ventana con perfil vacío; la línea de la
dirección es la que MyFitnessPal deja para el día de hoy, sin `date=`.

**Qué se aprendió de la estructura real.**

- La tabla es `table#diary-table`. Solo la primera `tr.meal_header` trae las
  columnas; las demás llevan una única celda con el nombre de la comida. Next
  ya usaba las columnas de la primera cabecera para todas.
- Cada celda de columna es texto seguido de `<div class="subtitle">`: el texto
  anterior al primer hijo, que es lo que toma el guion.
- Una fila de alimento no tiene `class`; el nombre es el texto de
  `a.js-show-edit-food`; calorías, fibra y azúcar son texto de la celda, y
  hidratos, grasa y proteína van en `span.macro-value` junto a un
  `span.macro-percentage`; la última celda es `td.delete`.
- Cada comida termina en una `tr.bottom` con sus propios totales y los enlaces
  de «Quick Tools»; al final hay filas `tr.total` (totales, objetivo diario,
  restante) y un `tfoot` con una fila sin `class` que repite las columnas. Esa
  fila no es hermana de ninguna cabecera, así que no se lee como alimento.
- El nombre de un alimento puede acabar en coma tras la unidad y llevar un
  porcentaje antes de la cantidad; la cantidad y la unidad se siguen separando.
- La página declara su día en un único `input#date_selector`.
- En la página en inglés el separador de miles es la coma (`9,999` en la fila
  del objetivo diario).

**Pruebas.** `MfpRealStructureTest` (JVM, tres pruebas: decodifica e interpreta
la respuesta guardada; otro día no se confirma) y
`MfpWebSessionDeviceTest.readsThePageWithTheStructureOfTheRealDiary` (el
`WebView` del Pixel ejecuta el guion real sobre el fixture y se espera la misma
lectura).

## 2. Versión `/es/`

En el Chrome del propietario, con su sesión web, se abrió
`https://www.myfitnesspal.com/es/food/diary` y se leyó solo: idioma, textos de
la primera cabecera, nombres de comida, rótulos de las filas de totales y la
forma de los números (cada cifra como `9`).

- Cabeceras: Calorías, Carbohidratos, Grasas, Proteínas, Fibra, Azúcar. Comidas:
  Desayuno, Almuerzo, Cena, Aperitivos. Misma tabla (`tr.meal_header`,
  `input#date_selector`).
- **El separador de miles es el punto**: el objetivo diario se escribe `9.999`
  donde la página en inglés escribe `9,999`. Leído con las reglas de la página
  en inglés, `1.600` sería 1,6.
- No llega a ocurrir: ninguna columna se reconoce,
  `mfp.page.columns_not_recognized`, y de esa página no se importa nada. Queda
  fijado en
  `theSpanishDiaryIsNotReadAtAllSoItsThousandsPointIsNeverTakenForADecimalPoint`
  (`shared/mfp-import`). Añadir nombres de columna de otro idioma exige tratar
  antes su formato numérico.

## 3. Servicio activado pero sin enlazar (defecto encontrado y corregido)

Al empezar las pruebas, una salida de MyFitnessPal (10:55) no produjo ninguna
lectura. `dumpsys accessibility` mostraba el servicio de Next en `Enabled
services` y en `Crashed services`, con `Bound services` vacío. El proceso de
Next había arrancado a las 10:24, después de la instrumentación de la entrega
anterior (que detiene la app). Desde entonces «Leer al salir» no funcionaba y
la pantalla seguía diciendo «Servicio de accesibilidad: activado».

El propietario lo apagó y encendió en los ajustes de accesibilidad y el sistema
volvió a enlazarlo (`capabilities=0`, `TYPE_WINDOW_STATE_CHANGED`).

Corrección: `MfpExitWatchService.connected` (verdadero entre
`onServiceConnected` y `onDestroy`; un proceso nuevo empieza en falso) y un
tercer estado en la pantalla, `mfp.exit.watch_not_running`: «activado, pero el
sistema no lo tiene en marcha», con el botón de los ajustes. Prueba JVM
`anEnabledServiceThatTheSystemDoesNotRunIsNotShownAsWorking`.

Consecuencia para el procedimiento: después de cada `verify.ps1 -DeviceTests`
en el Pixel del propietario hay que comprobar `dumpsys accessibility` y, si el
servicio aparece caído, pedirle que lo apague y encienda.

No se ha comprobado si el sistema vuelve a enlazarlo solo tras una muerte
normal del proceso (memoria); si no lo hiciera, la pantalla ya lo dice.

## 4. Teclado y cortina dentro de MyFitnessPal

Con el servicio enlazado. Observado por `adb` en solo lectura, una muestra por
segundo: actividad en primer plano, ventana con el foco, teclado visible y la
nota de la última lectura al salir que guarda Next.

| Hora | Qué pasó | Lectura de Next |
|---|---|---|
| 11:00:10 | MyFitnessPal al frente | ninguna |
| 11:00:18–11:00:28 | teclado abierto 10 s en el buscador de alimentos | ninguna |
| 11:00:28–11:00:41 | cortina de notificaciones abierta 13 s | ninguna |
| 11:00:41 | salida al inicio | — |
| 11:00:59 | — | «ninguna comida nueva ni cambiada» |

Ni el teclado ni la cortina, abiertos más tiempo que los 6 s de confirmación,
iniciaron una lectura; la única fue la de la salida, unos 18 s después.

(Una primera tanda, de 10:50 a 10:55, con el teclado y la cortina abiertos
varias veces, no cuenta: el servicio estaba caído.)

## 5. Hermes importando mientras Next lee

Log del sincronizador de Hermes en el EVO-X2, solo las líneas de resultado; el
resto no se copió.

| Salida | Next | Hermes |
|---|---|---|
| 10:18:35, con un alimento añadido | 10:18:48, «1 comida guardada en su borrador» | lectura desde 10:18:44; 10:18:51 `posted=1 failures=0` |
| 11:00:41, sin cambios | 11:00:59, «ninguna comida nueva ni cambiada» | 11:01:00 y 11:01:24, `posted=0 skipped=2 failures=0` |
| 11:07:23, sin cambios | 11:07:37, «ninguna comida nueva ni cambiada» | 11:07:40, `posted=0 skipped=2 failures=0` |

En la salida de las 10:18 las dos lecturas se solaparon en segundos y Hermes
importó la comida en `bolus_ai`. Todas las páginas del diario dieron 200 a
Hermes, con sus cookies presentes. Ninguna línea de error, límite de peticiones
ni desafío en el log de esa mañana.

## 6. Aviso de una lectura fallida

Sin tocar la sesión: el propietario apagó la red del móvil, con Bluetooth
encendido y sin modo avión.

| Hora | Qué pasó |
|---|---|
| 11:05:22 | Wi-Fi apagado |
| 11:05:42 | salida de MyFitnessPal |
| 11:05:50 | Next anota «no se leyó el diario (mfp.read.transport_failed)»; llega el aviso (confirmado por el propietario) |
| 11:06:19 | Wi-Fi encendido |
| 11:07:23 | nueva salida de MyFitnessPal |
| 11:07:37 | «ninguna comida nueva ni cambiada»; el aviso de fallo se retira (confirmado por el propietario) |

## 7. Verificación

`.\scripts\verify.ps1 -DeviceTests` sobre la rama `claude/mfp-phase8-close`,
con el Pixel como único dispositivo: Gradle `BUILD SUCCESSFUL`, lint,
comprobaciones de arquitectura, vectores de Legacy e instrumentación
**`OK (215 tests)`** (las 214 anteriores y la del fixture real). El receptor
Dexcom de Next estuvo en su estado por defecto durante la ejecución y se
rehabilitó al terminar.

Esa ejecución volvió a dejar el servicio de accesibilidad caído
(`Crashed services`, `Bound services` vacío), ya con la versión nueva
instalada. El propietario abrió el bloque MyFitnessPal y confirmó que la línea
dice ahora que el servicio está activado pero no en marcha; lo apagó y
encendió en los ajustes de accesibilidad y el sistema volvió a enlazarlo
(`Bound services` con el servicio, `Crashed services` vacío).

## 8. Las pruebas dejan el servicio como lo encontraron

El propietario preguntó por qué no se queda activo siempre y autorizó hacerlo
por `adb` al final de las pruebas. `scripts/RestoreExitWatchService.ps1`
(llamado por `verify.ps1 -DeviceTests`) quita y vuelve a poner el servicio en
el ajuste de accesibilidad, solo si ya estaba activado y Android lo lista como
caído.

- A mano, con el servicio caído: tras quitarlo y volver a ponerlo, `Bound
  services` lo muestra y `Crashed services` queda vacío.
- Cambiar el estado del receptor Dexcom (`pm default-state`, `pm enable`)
  reinició el proceso de Next y el sistema reenlazó el servicio solo.
- `verify.ps1 -DeviceTests` completo con el paso nuevo: `OK (215 tests)`, «Exit
  service of Next: switched off and on; Android no longer lists it as crashed»
  y, 15 s después de rehabilitar el receptor, el servicio enlazado.

Una ejecución anterior falló por una carrera en un ayudante de prueba ya
existente (`LoopbackTlsServer` aceptaba una conexión mientras se cerraba y
tumbaba el proceso de pruebas); se corrigió y la siguiente pasó entera.

## Qué no demuestra

- El fallo probado es de transporte (sin red). No se probó una sesión caducada
  o rechazada real: habría exigido cerrar la sesión del propietario. Ese camino
  está cubierto con páginas sintéticas (`mfp.page.session_rejected`, JVM y
  dispositivo).
- En la prueba sin red el ajuste global de datos móviles siguió leyéndose como
  encendido; consta el Wi-Fi apagado y que la lectura falló.
- La simultaneidad con Hermes está observada en tres salidas de una mañana, no
  durante días.
- La estructura es la de un día concreto con dos comidas con alimentos. No se
  vio un alimento con mil o más en alguna columna, ni un diario con otras
  columnas.
- La página `/es/` se leyó en el ordenador; la que cargan Next y Hermes sigue
  llegando en inglés.
