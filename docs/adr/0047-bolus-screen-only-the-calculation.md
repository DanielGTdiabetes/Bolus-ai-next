# ADR 0047: Bolo solo con el cálculo

- Estado: aceptada (petición del propietario, 2026-12-04)
- Alcance: presentación de Bolo, Historial y Diagnóstico de Android; no cambia
  el motor, los bloqueos, los códigos estables ni lo que se persiste.
- Amplía: ADR 0041 (orden de Bolo), ADR 0045 (Historial), ADR 0025 (límites).

## Contexto

Palabras del propietario (2026-12-04): el menú de cálculo de bolo «no lo veo
coherente, aparecen demasiados datos que no deberían de estar ahí, como los
límites de ajustes o el historial de la insulina; esos datos deberían de estar
en otros menús». Tras ADR 0041, Bolo mostraba además del cálculo el registro de
dosis completo (empezar, anotar a mano, lista y anular), el registro de comidas
completo, los límites del perfil, la identidad del motor y la huella de
entradas, y un enlace a Ajustes. Historial (ADR 0045) ya edita y anula dosis y
comidas.

## Decisión

1. **Bolo** queda: glucosa → «¿Qué vas a comer?» con Comidas, Mis platos y
   Alimentos → comida elegida → entradas del cálculo plegables (hidratos con
   Warsaw, glucosa, IOB, ejercicio, entrega) → «Calcular bolo» y el resultado
   con su desglose plegado → **un único botón** «Registrar X U como bolo puesto
   ahora» con su nota (comida y segunda dosis, ADR 0037 y 0038) → «Detalles
   técnicos» plegado (ADR 0017).
   - Sin total que registrar, Bolo no dice nada del registro de dosis.
   - Con total y el registro sin empezar o ilegible, se muestra la causa real
     («No se puede registrar: el registro de dosis está sin empezar. Se empieza
     en Historial.» o el código de lectura) y, si está sin empezar, «Abrir
     Historial». El total sigue en pantalla.
   - Sale el texto largo bajo «IOB · Del registro»; el bloqueo de un IOB
     desconocido sigue explicándose en el resultado con su causa.
2. **Historial** gana dos tarjetas plegables arriba, «Anotar dosis» y «Anotar
   comida»: empezar cada registro (con la misma confirmación) o anotar una dosis
   o una comida tomada ahora. Empiezan abiertas mientras su registro está sin
   empezar y plegadas después; el estado plegado vive en memoria mientras
   Historial se repinta. Listar, editar y anular siguen como en ADR 0045. Los
   textos «se empieza en Bolo» de Inicio, Predicción e Historial pasan a «se
   empieza en Historial».
3. **Diagnóstico** gana la tarjeta «Cálculo de Bolo»: versión y límites del
   perfil con el que calcula Bolo (el mismo texto de ADR 0025, etiqueta
   `test_calc:limits`) y, si hay un cálculo en la sesión, motor, reglas, SHA de
   Legacy, huella de entradas y reglas no aplicadas (`test_calc:identity`).
4. El enlace a Ajustes desaparece de Bolo; Ajustes sigue en el menú.

### Lo que no se ha movido

- **Estrategia Warsaw.** El propietario aceptó llevarla a Ajustes, pero en
  bolus_ai es un campo de cada petición (`BolusRequestV2.strategy`, ADR 0029,
  §5) y no de los ajustes. Llevarla a Ajustes exige un campo nuevo del perfil
  con migración de `clinical-profile.db`; queda como cambio aparte y sigue
  dentro de «Hidratos» en Bolo.
- **Detalles técnicos de bloqueo** siguen en Bolo, plegados tras un botón: ADR
  0017 (B6–B8) los fija ahí y Diagnóstico ya los muestra también.

## Seguridad y consistencia

- Ninguna regla, valor ni bloqueo cambia. El IOB «Del registro» lee el mismo
  registro, se anote desde Bolo o desde Historial.
- Cada anotación sigue confirmándose, usa un identificador de evento por
  intención y se guarda antes de repintar; nada se sincroniza.
- Registrar el total sigue exigiendo la petición de la que salió, para que el
  registro de auditoría esté completo (ADR 0028).

## Pruebas

`ActivityDeviceTest` (Historial anota dosis y comidas, plegadas una vez
empezados; sin registros empieza ambos desde Historial y Bolo ya no muestra
sus campos), `ClinicalProfileConfirmationUiDeviceTest` (los límites salen de
Bolo), `BolusProfileDetailsDeviceTest` (Diagnóstico muestra la versión
confirmada, sus límites y la identidad; aísla el registro de Dexcom como exige
ADR 0021), `TestCalculationDeviceTest` (huella e identidad
fuera de Bolo), `ActivitySummaryTest` y `BolusLayoutTest` actualizados.

## Reversión

Revertir el PR. No hay datos ni migraciones que deshacer.
