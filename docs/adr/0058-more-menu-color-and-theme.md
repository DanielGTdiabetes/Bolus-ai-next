# ADR 0058: menú «Más» sin duplicados, acentos de color y tema elegible

- Estado: **aceptado e implementado el 2026-12-05**
- Fecha: 2026-12-05
- Fase: 7. Uso en paralelo con `bolus_ai`
- Responsables de decisión: el propietario («tal vez deberíamos añadir algunos
  detalles en color», 2026-12-05, y el encargo de quitar del menú lo que ya se
  alcanza desde las pestañas); Claude lo técnico
- Evidencia clínica requerida: ninguna. Solo presentación: no cambia el motor,
  los bloqueos fail-closed, los códigos estables ni lo que se persiste

## Contexto

«Más» repetía casi todo el menú de `bolus_ai` (`frontend/src/pages/MenuPage.jsx`
en `main` `e48c4ab896751091f323379b17c6211aff793487`), aunque en Next la mitad de
esas entradas ya están a un toque desde una pestaña. «Comprobar ISF» solo abría
Ajustes en la última sección elegida, que no decía nada del análisis. La app
seguía siempre el tema del sistema y apenas tenía color fuera de Inicio.

## Decisión

### 1. Inventario de «Más»

El [ADR 0077](0077-site-by-total-basal-prefill-press-feedback.md) (2026-12-06)
quita «Móvil», renombra «Ajustes móvil» a «MyFitnessPal», «Diagnóstico» pasa a
llamarse así en pantalla y «Predicción» queda como «¿Y si…?».

| Entrada | Lleva a | También desde | Decisión |
|---|---|---|---|
| Móvil | `native/mobile` | — | se queda (único acceso) |
| Diagnóstico | `native/diagnostics` | Estado, Móvil, Ajustes móvil, Ajustes → Logs, avisos | se queda: es la consulta diaria de comparación y lo demás está a dos niveles |
| Báscula | `/scale` | Inicio, Escanear | fuera |
| Ajustes móvil | `native/settings` | Móvil | se queda: contiene el enlace de MyFitnessPal |
| Mi compañero | `/notifications` | pestaña Compañero | fuera |
| Predicción | `/forecast` | Inicio (tarjeta de glucosa), Compañero | fuera |
| Basal | `/basal` | Compañero | fuera |
| Comprobar ISF | `/settings` | — | fuera (punto 2) |
| Escanear comida | `/scan` | pestaña Escanear | fuera |
| Calcular bolo | `/bolus` | pestaña Bolo, Inicio, Escanear | fuera |
| Alimentos | `/food-db` | Inicio, Bolo | fuera |
| Favoritos | `/favorites` | Inicio, Bolo | fuera |
| Historial | `/history` | Inicio («Ver todo»), Ajustes → Datos | fuera |
| Aprendizaje | `/learning` | — | se queda (único acceso) |
| Sugerencias | `/suggestions` | Compañero | fuera |
| Mapa corporal | `/bodymap` | — | se queda (único acceso) |
| Perfil | `/profile` | Compañero | fuera |
| Suministros | `/supplies` | Compañero | fuera |
| Estado | `/status` | — | se queda (único acceso) |
| Ajustes | `/settings` | Perfil, Ajustes móvil | se queda: es la entrada natural de Ajustes |
| Manual | `/manual` | — | se queda (único acceso) |

Quedan tres grupos: «Integraciones Android», «Aprendizaje y registro» y «Cuenta y
sistema». Todos los destinos siguen alcanzables desde Inicio con controles
visibles (`NavigationDeviceTest` los recorre todos); `PresentationTest` impide
volver a listar en «Más» una pestaña o algo que ya enlaza una pantalla de pestaña.

### 1 bis. Compañero solo con avisos — decisión del propietario, 2026-12-05

Tras usar la app, el propietario pidió: sin acceso a Predicción en Inicio («se
está mostrando ya en esa misma pantalla»); en Compañero «solo deberían estar los
avisos que hay pendientes y no los ajustes»; Asistente basal y Suministros
«dentro de la configuración en Más». Sustituye a las filas de la tabla anterior
que dejaban Predicción en Inicio y Basal, Sugerencias, Perfil y Suministros en
Compañero:

- **Inicio** no enlaza a Predicción: ya dibuja su gráfica, su carril y su banda.
- **Compañero** muestra el estado de los avisos y los episodios activos con sus
  botones, y nada más. Mientras los avisos están sin configurar o desactivados
  ofrece «Ajustes de avisos», que abre Ajustes → Avisos.
- **Ajustes → Avisos** (sección nueva) es el formulario de preferencias de los
  avisos de glucosa (ADR 0053), el mismo, con su único «Guardar».
- **«Más»**: Predicción, «Resumen de la noche» (ADR 0061) y Sugerencias pasan a
  «Aprendizaje y registro»;
  Asistente basal, Suministros y Mi perfil, junto a Ajustes, en el grupo
  «Configuración y sistema» (antes «Cuenta y sistema»). Esas pantallas marcan
  la pestaña «Más».
- El botón de un aviso («Ver tendencia», «Revisar») sigue abriendo Predicción.

Solo cambia dónde se abre cada pantalla: ninguna desaparece, y no cambian los
avisos, su evaluación ni lo que se guarda.

### 2. «Comprobar ISF»

En `bolus_ai` es `frontend/src/components/settings/IsfAnalyzer.jsx` sobre
`backend/app/services/isf_analysis_service.py`: busca correcciones «limpias» en
7, 14 o 30 días y clasifica el ISF de cada franja horaria. Es la regla clínica
LF-017, sin trazar ni aprobar en Next. No se implementa aquí. Sale del menú y
Ajustes → Análisis dice la causa real («Next todavía no lo tiene») en lugar de
«Patrones y absorción no disponibles todavía». Queda pendiente la decisión del
propietario sobre si se audita y porta como siguiente capacidad.

Actualización del 2026-12-05: el propietario lo pidió y el
[ADR 0059](0059-isf-check.md) lo implementa en Ajustes → Análisis. Sigue fuera
de «Más».

### 3. Color

Acento moderado sobre la paleta existente, en claro y oscuro:

- títulos de pantalla en el color de acento;
- grupos de «Más» con una barra y el título en su tono (verde azulado, violeta y
  ámbar: `tone_teal`, `tone_violet`, `tone_amber`);
- la pestaña abierta en acento y las demás en gris, para que el color diga dónde
  se está;
- botón principal con `on_accent` (blanco en claro, azul muy oscuro en oscuro).

Los estados conservan sus colores (`error_text`, `non_authoritative_*`). Todos
los pares nuevos superan 4,5:1 (WCAG AA) en ambos temas: `PresentationTest`
lo comprueba sobre los XML y `DarkThemeDeviceTest` sobre los recursos del móvil.

### 4. Tema

Ajustes → Apariencia: «Sistema», «Claro» u «Oscuro», como formulario con un único
«Guardar» (ADR 0034); «Guardar» se activa al cambiar la elección. Se guarda en
la preferencia local `appearance/theme` (sin copia de seguridad ni
sincronización); un valor ausente o desconocido sigue al sistema, que es como se
veía Next hasta ahora. `MainActivity.attachBaseContext` sustituye solo los bits
de noche de la configuración y «Guardar» recrea la actividad, que vuelve a
Ajustes → Apariencia. No se usa AppCompat: los temas siguen siendo
`Theme.Material` de `values` y `values-night`.

## Consecuencias

- Menos entradas en «Más» y ninguna que lleve a algo que ya está en una pestaña.
- `bolus_ai` no se modifica ni recibe nada; Next no cambia de autoridad.
- iOS: la elección de tema es un detalle de cada plataforma; no afecta al dominio.

## Pruebas

- `PresentationTest` (JVM): menú sin duplicados ni «Comprobar ISF», tema
  (`ThemeChoice.uiMode`, valores desconocidos) y contraste de la paleta.
- `NavigationDeviceTest`: todos los destinos alcanzables; Apariencia y Avisos
  como formularios.
- `GlucoseAlertDeviceTest`: Compañero sin formulario ni enlaces, y el formulario
  en Ajustes → Avisos (2026-12-05).
- `DarkThemeDeviceTest`: contraste de los colores nuevos, «Más» en ambos temas y
  el tema guardado gana al del sistema.
