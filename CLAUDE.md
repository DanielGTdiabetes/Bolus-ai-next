# CLAUDE.md

@AGENTS.md

`AGENTS.md`, importado arriba, contiene todas las reglas del proyecto y vale igual para
Claude Code y para Codex. Aquí solo va lo imprescindible para empezar:

- **Solo uso didáctico.** No es un producto sanitario. No presentes la app ni sus resultados
  como aptos para tratarse.
- **¿Primera vez con este repositorio?** Lee `AGENTS.md` §0 y sigue
  [`docs/INSTALACION.md`](docs/INSTALACION.md) para compilar, instalar y configurar.
- **No inventes ni copies valores clínicos**, y no quites un bloqueo para que salga un
  resultado.
- **Compilar:** `./gradlew :android:app:assembleDebug` (`.\gradlew.bat` en Windows).
- **Verificar antes de entregar:** `.\scripts\verify.ps1` con PowerShell 7.
- **Dónde está cada cosa:** motor de cálculo en `shared/bolus-engine`, app en `android/app` y
  decisiones en `docs/adr`.
- No cambies reglas de `AGENTS.md` en este archivo: se editan allí, en un solo sitio.
