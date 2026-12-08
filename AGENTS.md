# Plugin Portal development

- Use the Gradle wrapper and Bun scripts. Keep unrelated dirty files and running sessions.
- Commit logical changes with `committer "message" <exact files>`. Never stage `.` or rewrite history. Push only when authorized.
- Shared platform-neutral code belongs in `core/`; platform APIs belong in `platforms/bukkit/`, `platforms/velocity/` and `platforms/sponge/` (proof of concept on `feat/sponge-poc`, compiled against the Java 25 Sponge API at release 17); the one public JAR belongs in `distribution/`. Use `build-logic/` for Gradle conventions.
- Build with `./gradlew :distribution:shadowJar`; compile compatibility alias `:plugin:compileKotlin` checks every platform. Publishing tasks live under `:distribution`.
- Local management is free, except the Premium commands listed in COMMANDS.md. Recognizing installed plugins (`recognize`, `recognizeAll`, and first-start onboarding) stays Premium: "the recognizing is a big reason people actually pay for premium" (Dawson, 2026-12-08). Without Premium, onboarding stays silent: Plugin Portal never advertises Premium in startup or onboarding messages (Dawson, 2026-12-08: "don't advertise in the onboarding messages and stuff like that"; Hangar bans ads). Paid network entitlement, ownership, linking, and revocation are enforced by the hosted API. Do not add new local premium gates or embedded secrets.
- Network frames are scoped catalog operations. Keep explicit targets, durable operation IDs, offline skipping, restart staging, and feature enforcement. The update blacklist applies to updateAll only; an explicit update of one plugin ignores it, locally and remotely. Never add arbitrary remote shell, URL, or restart execution.
- Production endpoints are the default. Local URLs require `-Dpluginportal.dev=true`; `pluginportal.apiUrl` only applies in development.
- Never log keys, link codes, poll secrets, node credentials, or WebSocket tickets. Do not commit runtime files or generated artifacts.
- For cross-repo changes, rebuild the API shared contracts first. Use the sibling API's `bun run smoke:network` for real OrbStack flows. Do not use production databases or credentials.
- Keep README, COMMANDS, hosted docs, and network operating guidance consistent. Distinguish tested runtime support from compile support and local validation from cloud deployment.
