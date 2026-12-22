# ADR 0111: avisos que insisten, comidas repetidas y modelo de lenguaje opcional

- Estado: **propuesto**. Nada de esto está implementado
- Fecha: 2026-12-22
- Fase y criterio de aceptación: fase 7 (uso en paralelo); LF-015 (gráfica), LF-018 (patrones) y LF-026 (avisos)
- Responsables de decisión: el propietario, con las preguntas del final
- Evidencia clínica requerida: pendiente para las cifras de los avisos. Ninguna regla de dosis cambia
- Se apoya en: ADR 0053, 0091 y 0098 (avisos), 0062 (proveedores), 0093 (recorrido de la comida)

## Contexto

El propietario preguntó por una IA en el Pixel que no genere bolos, pero que reconozca comidas iguales y dibuje su
curva en la gráfica de predicción, gestione las alarmas e insista más si es de noche y no ha respondido. Después
propuso otra versión: «utilizar qwen 4 que está en el evo-x2».

Lo que ya hay:

- El riesgo de hipoglucemia se repite cada N minutos, también en horas de descanso. Tras «Entendido» o «Descartar» el
  episodio no vuelve a avisar mientras siga abierto, aunque la glucosa continúe bajando (`isDue`, `resolveAbsent`).
- El recorrido de la última comida (ADR 0093) agrupa por franja, tramo e hidratos. No distingue platos.
- El proveedor «Compatible con OpenAI» (ADR 0062) ya habla con un servidor propio por HTTP en la red local.

## Decisión propuesta

### 1. Avisos: reglas deterministas en el móvil

Ningún modelo decide si suena un aviso, cuándo ni con qué fuerza. Vive en `org.bolusai.engine.alerts`, sin red.

- Un riesgo de hipoglucemia sin respuesta en las horas elegidas sube de nivel: repetición más frecuente, más
  vibración y, si el propietario lo acepta, sonido de alarma.
- «Entendido» deja de ser definitivo si la glucosa sigue bajando lo que el propietario decida.
- «Sin respuesta» es que no se ha pulsado ningún botón del aviso. Android no dice si alguien lo ha mirado.
- Nace apagado. Apagado, los avisos y sus vectores son los de antes. Las cifras no se proponen aquí.

### 2. Comidas repetidas: estadística en el móvil

- Se agrupan comidas del registro por plato e hidratos parecidos y se calcula el cambio de glucosa observado después.
  Es la respuesta observada, no la absorción aislada: también influyen la dosis y la insulina activa.
- Antes de dibujar nada se mide, en un periodo que el ajuste no ve, contra el recorrido del ADR 0093. Solo se dibuja
  si mejora. Se enseña cuántas repeticiones hay y, si faltan, se queda la línea actual.
- No entra en el bolo, el IOB, el COB ni Autosens.

### 3. Modelo de lenguaje: ayuda opcional

Sirve para dos cosas: proponer que dos nombres son el mismo plato, y redactar un resumen a partir de cifras que ya ha
calculado Next. No calcula curvas ni cifras. Una agrupación propuesta solo vale cuando el propietario la acepta y se
guarda en el móvil. Desde entonces funciona sin el modelo.

| | Qwen en el EVO-X2 | Gemini Nano en el Pixel |
| --- | --- | --- |
| Segundo plano | posible | bloqueado por Android |
| Sin red o fuera de casa | no, salvo VPN | sí |
| Tamaño y contexto | el del equipo | limitado y con cupo |
| Adaptador en Next | existe para fotos, hay que ampliarlo a texto | no existe |

Se propone **Qwen en el EVO-X2** y dejar Gemini Nano fuera de esta entrega. Reglas:

- Apagado por defecto. Si no responde, no cambian los avisos, la gráfica ni el bolo, y se dice la causa.
- Se envían nombres de platos y nutrientes para agrupar, y agregados para resumir. No se envían identificadores ni
  credenciales. La conexión es HTTP en claro, así que se limita a la red propia.
- La respuesta se valida con un esquema estricto, como en el ADR 0062. Un texto que no cumple se descarta.
- El EVO-X2 no pasa a ser necesario para ninguna función: la agrupación también se puede hacer a mano.

**Red.** `LocalNetwork` admite 10/8, 172.16/12, 192.168/16, enlace local, loopback y ULA IPv6. Una dirección Tailscale
`100.64.0.0/10` se rechaza hoy. Fuera de casa hace falta una VPN que llegue a la dirección local del equipo, o ampliar
esa lista en una decisión aparte.

## Alternativas consideradas

- Que el modelo gestione los avisos: descartada. Depende de red o de tener la app abierta, y no es determinista.
- Que el modelo prediga la curva: descartada. No se puede reproducir ni acotar su error.

## Consecuencias

Tres entregas independientes, en el orden 1, 2 y 3. Avisos y estadística son comunes con iOS. La entrega de sonido
y vibración es de cada plataforma.

## Seguridad y pruebas

- Avisos: vectores actuales intactos con la opción apagada, subida de nivel, cruce de medianoche, reinicio del móvil,
  «Entendido» y nueva bajada, lecturas ausentes.
- Comidas: pocas repeticiones, nutriente desconocido, comidas solapadas y medida fuera del ajuste.
- Modelo: respuestas sintéticas inválidas, servidor apagado, tiempo agotado y dirección no local.

## Sin comprobar

- Qué versión exacta de Qwen hay en el EVO-X2, con qué servidor, en qué puerto y si admite imágenes.
- Con qué fiabilidad agrupa platos en español. Se mide con nombres reales aceptados o rechazados por el propietario.

## Preguntas para el propietario

1. ¿Cuántos minutos sin respuesta antes de insistir más, y en qué horas?
2. ¿Puede sonar? El ADR 0098 fijó vibración sin sonido.
3. ¿Qué bajada, o qué glucosa, vuelve a avisar después de «Entendido»?
