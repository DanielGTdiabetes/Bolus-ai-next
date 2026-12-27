# ADR 0130: curva propia de las dosis de NovoRapid

- Estado: **aceptado e implementado el 2026-12-27** como regla candidata (`usableForTreatment = false`)
- Fecha: 2026-12-27
- Responsables de decisión: el propietario (la curva propia y el pico de 75 min); Claude lo técnico
- Amplía: ADR 0027 (acción de la insulina), 0097 (modelo exponencial) y 0129 (insulina de cada dosis)

## Contexto

Next calculaba el IOB de toda dosis rápida con la única acción guardada en Ajustes, la de Fiasp. NovoRapid actúa más tarde:
a la misma hora queda más por actuar y la corrección siguiente debería ser menor.

`bolus_ai` (`main` `e48c4ab896751091f323379b17c6211aff793487`) tampoco lo distingue: su «Tipo de Insulina» es una sola curva
para todas las dosis. Esto es una divergencia declarada.

## Cifras enseñadas antes de decidir

Con el motor de Next, DIA 5 h, pico 60 min, ISF 75,5, objetivo 105, ratio 8 g/U, paso 0,5 U, 48 g de hidratos, glucosa 250 y
flecha plana, tras una dosis de NovoRapid (sin Autosens):

| Dosis anterior | Tiempo | Antes | Pico propio 75 | Tabla de NovoRapid |
|---|---|---|---|---|
| 6 U | 2 h | 6 U | 6 U | 6 U |
| 6 U | 2 h 30 | 7 U | 6,5 U | 6 U |
| 6 U | 3 h | 7,5 U | 7 U | 6,5 U |
| 6 U | 4 h | 8 U | 7,5 U | 8 U |
| 10 U | 3 h | 7 U | 6,5 U | 6 U |
| 10 U | 3 h 30 | 7,5 U | 7 U | 7 U |
| 10 U | 4 h | 7,5 U | 7,5 U | 7,5 U |

El propietario: «Sí, pico de 75 min» y «Añado la curva solo para NovoRapid, editable en Ajustes; Fiasp sigue igual».

## Decisión

1. **Motor.** `InsulinDose`, `AutosensTreatment`, `IsfTreatment` e `HypotheticalActivity` llevan `ownPeakMinutes`, nulo salvo
   en una dosis de NovoRapid. Con él, la dosis actúa con el modelo exponencial (`WALSH`), ese pico y la DIA de la acción, sea
   cual sea la curva elegida para las demás. 75 min es el pico de ese modelo para insulinas rápidas de adulto en oref0 y Loop.
2. **Ajustes.** Esquema de contenido 15 del perfil, `insulin_peak_novorapid`: «Pico con NovoRapid», en «Acción de la insulina».
   Vacío son 75 min, dicho en el campo: es la cifra aprobada para esta regla. Así una dosis de NovoRapid no deja a la
   persona sin cálculo por no haber abierto Ajustes. No se usa para nada más.
3. **Dónde actúa.** IOB y bolo, avisos que leen el IOB, gráficas de lo que queda por actuar, «Con este bolo» (con la insulina en
   uso), Autosens, «Comprobar ISF» y los candidatos de «Glucosa futura».
4. **Bloqueo.** Un pico que no tiene curva con la DIA (cero, o desde la mitad de la DIA) bloquea con
   `iob.action.own_peak_incompatible` mientras la dosis pueda actuar.
5. **Fiasp idéntico.** El texto de la petición solo escribe `own_peak_min` si lo hay: sin NovoRapid, la huella y la auditoría son
   las de antes, byte a byte, y la versión del motor no cambia.

## Límites declarados

- La DIA es común a las dos insulinas.
- Con otra curva en Ajustes (lineal, bilineal), una dosis de NovoRapid puede dejar menos IOB que antes: 1 U a las 3 h con DIA
  4 h pasa de 0,25 U (lineal) a 0,08 U. Las cifras de arriba son con la exponencial.
- Corregir la insulina de una dosis ya anotada cambia su IOB desde ese momento; los cálculos registrados no se tocan.
- Una versión anterior de Next no abre unos ajustes con este pico guardado.

## Pruebas

`CandidateIobTest`, `LocalAutosensTest`, `IsfCheckTest`, `ActivityLaneTest`, `ProfileNovoRapidPeakTest`, `NovoRapidCurveTest` (en `DoseHistoryCalculationTest.kt`) y
`ClinicalProfilePreBolusDeviceTest` (esquema 15 en SQLite).

## Reversión

Revertir la integración: las dosis de NovoRapid vuelven a la acción de Ajustes. Unos ajustes ya guardados con el esquema 15
exigen una versión que lo lea.
