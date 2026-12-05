# Validación de la báscula Prozis — 2026-12-05

- ADR: [0075](../adr/0075-prozis-scale.md). Legacy auditado: `bolus_ai` `e48c4ab896751091f323379b17c6211aff793487`.
- Rama: `claude/scale-prozis`.

## Automático

| Comprobación | Resultado |
|---|---|
| `scripts/verify.ps1` (JVM, lint, arquitectura, permisos) | en verde sobre `main` 6e8eb12 integrado |
| `ScaleDeviceTest`, `DexcomG7ReceiverDeviceTest`, `AndroidDexcomSenderEvidenceTest` en el Pixel | OK (23) antes de los cambios nacidos de la prueba real; `ScaleDeviceTest` repetida después |

## Con la báscula real (Pixel, con el propietario)

La radio Bluetooth no se puede probar sin el aparato. La báscula se anuncia como «PROZIS Bit Scale».

| Paso | Esperado | Resultado |
|---|---|---|
| Inicio → Báscula → «Conectar» (primera vez) | Android pide «dispositivos cercanos»; después «Buscando…», «Conectando…», «Conectada · PROZIS…» | correcto, sin emparejar |
| Poner objetos de peso conocido | el mismo peso que marca la báscula | correcto: 22, 220 y 242 g |
| «Tarar» con el objeto encima | 0 g | correcto |
| Retirar un recipiente tarado | sin peso, con su causa y la indicación de tarar | correcto (tramas `FF EA`, `FF 0E`: peso negativo) |
| Batería | porcentaje del aparato | 92 % y 91 % (byte 1: `5C`, `5B`) |
| Tras conectar, sin nada encima | 0 g (tara al conectar) | corregido tras la prueba: mostraba «-- g» porque la báscula no envía trama si ya está en cero; pendiente de repetir |
| «Usar peso en Alimentos» y elegir un alimento | los gramos pesados y sus hidratos | pendiente |
| Apagar la báscula conectada | «La báscula se ha desconectado» y sin peso | pendiente |
| «Conectar» con la báscula apagada | a los 15 s, «No se encontró la báscula» | pendiente |

## Lo que cambió la prueba real

- La báscula solo notifica cuando el peso cambia: se retiró la caducidad de 3 s, que dejaba «-- g» en reposo.
- El segundo byte de la trama es la batería: se muestra.
- 0 g al aceptar la báscula la orden de tara, sin esperar a una trama.
- Decisiones del propietario en la prueba: sin la línea «Última trama», sin el pie «Función local pendiente» y sin
  «Usar peso como hidratos en Bolo» (se pesan platos, no hidratos).
