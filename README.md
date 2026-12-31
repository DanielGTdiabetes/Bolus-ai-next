# Bolus AI Next

App Android para apoyar el cálculo del bolo de insulina en diabetes tipo 1 con plumas.
Calcula y guarda todo en el propio móvil: no necesita servidor, cuenta ni conexión a
Internet para el cálculo.

> [!CAUTION]
> **Proyecto personal compartido solo con fines didácticos y de estudio.**
>
> - **No es un producto sanitario.** No está certificado ni validado clínicamente y no debe
>   usarse para decidir un tratamiento.
> - **No es consejo médico.** Las decisiones sobre insulina se toman con tu equipo médico.
>   Un cálculo erróneo puede causar una hipoglucemia o una hiperglucemia graves, incluso
>   mortales.
> - **Sin garantía ni responsabilidad.** Se ofrece tal cual, puede contener errores y no
>   tiene soporte. Quien lo compila, instala, modifica o usa lo hace por su cuenta y riesgo.
>   En la medida en que lo permita la ley, el autor y quienes colaboran no se hacen
>   responsables de ningún daño derivado de su uso.

> [!WARNING]
> **Bolus AI Next está pensada para trabajar con una app Dexcom G7 modificada.**
> La glucosa automática no viene de la app oficial ni de la API de Dexcom: la envía
> dentro del propio móvil una versión modificada de la app Dexcom G7. Este proyecto
> no incluye esa app ni explica cómo obtenerla o modificarla.
>
> Riesgos de usar una app modificada:
>
> - **No es oficial.** Dexcom no la ha revisado, no le da soporte y no tiene
>   relación con este proyecto. Usarla puede incumplir sus condiciones y dejarte
>   sin su asistencia.
> - **Puede fallar sin avisar.** Las lecturas pueden faltar, llegar tarde o ser
>   erróneas, y las alarmas de glucosa de esa app pueden no sonar.
> - **Una actualización puede cortar la recepción**, tanto de la app como de Android.
> - **Una glucosa errónea da un bolo erróneo**, con riesgo de hipoglucemia o
>   hiperglucemia graves. Si la lectura no cuadra con cómo te encuentras,
>   compruébala con un medidor capilar antes de decidir.
>
> **Tal como está publicado, el código solo acepta la instalación de su autor:** una
> versión y una firma exactas de la app Dexcom, junto con otras dos apps suyas
> ([`DexcomPermissionSetPolicy.kt`](android/app/src/main/java/org/bolusai/next/glucose/dexcom/DexcomPermissionSetPolicy.kt),
> [ADR 0023](docs/adr/0023-dexcom-existing-transport-trust.md)). Con cualquier otra
> instalación, Next rechaza las lecturas. Sin ellas se puede escribir la glucosa a mano.

## Qué hace

- **Bolo:** comida, corrección, insulina activa, fibra, grasa y proteína, ejercicio y bolo
  dual, con el desglose de cada paso y la causa cuando algo impide calcular.
- **Glucosa:** última lectura con su antigüedad y su flecha, gráficas, estadísticas, widget
  y fondo de la pantalla de bloqueo.
- **Registro:** dosis rápidas y basales, comidas, ejercicio, zonas de inyección y
  suministros.
- **Avisos:** bajadas y subidas de glucosa, segunda dosis del bolo dual, basal y comidas sin
  dosis anotada.
- **Comidas:** platos propios, base de alimentos, código de barras, foto del plato, báscula
  Bluetooth Prozis y MyFitnessPal.
- **Conexiones opcionales:** envío a Nightscout y notas en la app de Dexcom.
- **Copias de seguridad** en un archivo elegido por la persona.

Solo hay versión para Android. El motor de cálculo es común en Kotlin Multiplatform para
poder usarlo en iOS más adelante.

## Cómo instalarla

La guía completa está en [`docs/INSTALACION.md`](docs/INSTALACION.md): requisitos,
compilación, primera configuración y qué hay que cambiar para otro móvil. Está escrita para
seguirla a mano o dársela a un agente como Claude Code o Codex.

La app empieza sin ratio, sensibilidad, objetivo ni límites. Cada persona escribe los suyos;
los que aparecen en la documentación y en las pruebas no sirven de ejemplo.

## Principios

- **Seguridad > consistencia > disponibilidad > comodidad.**
- **Nada inventado:** si falta un dato necesario, se bloquea ese cálculo y se dice la causa.
  Una insulina activa desconocida nunca cuenta como `0`.
- **Primero en el móvil:** perder Internet no impide calcular ni guardar.
- **Un único motor de cálculo**, en `shared/bolus-engine`, probado contra casos de
  referencia.

## Estado

- En desarrollo. Solo se prueba en el móvil del autor.
- Sustituye a [`bolus_ai`](https://github.com/DanielGTdiabetes/bolus_ai), que en la
  documentación aparece como «Legacy» y sirve de referencia para comparar resultados.
- Todo resultado del motor lleva `usableForTreatment = false`: el proyecto no le concede
  autoridad de tratamiento.
- Lo que falta por cubrir está en el
  [inventario funcional](docs/audit/legacy-functional-inventory.md).

## Estructura

```text
android/   App Android
shared/    Motor de cálculo y módulos comunes (Kotlin Multiplatform)
scripts/   Verificación y captura de casos de referencia
tools/     Herramientas auxiliares
docs/      Guía de instalación, decisiones (adr/), validaciones y auditorías
```

## Documentación

- [`docs/INSTALACION.md`](docs/INSTALACION.md): instalar y configurar la app desde cero.
- [`AGENTS.md`](AGENTS.md): reglas de trabajo, seguridad y decisiones del autor. Los agentes
  deben leerlo antes de cambiar código.
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md): arquitectura.
- [`docs/adr/`](docs/adr/): cada decisión, con su motivo.
- [`docs/EXECUTION_PLAN.md`](docs/EXECUTION_PLAN.md) y [`docs/ROADMAP.md`](docs/ROADMAP.md):
  plan de trabajo e hitos.
- [`docs/safety/DATA_HANDLING.md`](docs/safety/DATA_HANDLING.md): tratamiento de datos.
- [`docs/licenses/`](docs/licenses/): licencias de componentes de terceros.

Los documentos fechados de `docs/validation/` y `docs/audit/` cuentan lo que pasaba ese día,
no el estado actual.
