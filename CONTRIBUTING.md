# Contributing

Thanks for working on Plugin Portal.

## Development

- Use the Gradle wrapper included in this repository.
- Keep shared services in `core/`, platform APIs in `platforms/bukkit/` or `platforms/velocity/`, and packaging in `distribution/`. `build-logic/` holds Gradle conventions. `plugin/` keeps compatibility task aliases.
- Do not commit built JARs, server run folders, API keys, or local config files.
- Public plugin builds should use production Plugin Portal endpoints by default.
- Localhost API/socket URLs should require the development flag, for example `-Dpluginportal.dev=true`.
- The hosted Plugin Portal API, dashboard, release storage, and entitlement services are closed-source infrastructure and are not part of this repository.

## Endpoint Configuration

The API endpoint configuration is located in:

```text
core/src/main/kotlin/gg/flyte/pluginportal/common/util/HttpInfo.kt
```

Release builds use:

- API: `https://api.pluginportal.link` (`https://v3.pluginportal.link` serves the same API for 3.x installs)
- WebSocket: `wss://api.pluginportal.link`
- Dashboard/editor links: `https://pluginportal.link`

Local development uses localhost only when the server starts with:

```bash
-Dpluginportal.dev=true
```

## Useful Commands

The common development loop is available through `make`:

```bash
make test   # Fast MockBukkit checks
make check  # Tests plus a complete build
make smoke  # Disposable real-Paper install test
make paper  # Reusable Paper server connected to the local API
```

`make paper` passes the localhost development flag automatically. It expects the API at
`http://localhost:3001` and keeps its server files in `run/latest`.

The underlying Gradle commands remain available when a more specific task is needed.

Compile the plugin:

```bash
./gradlew :plugin:compileKotlin
```

Run tests:

```bash
./gradlew test
```

Build the release JAR:

```bash
./gradlew :distribution:shadowJar
```

Run a local Paper test server:

```bash
./gradlew :plugin:runServer
```

Run the automated Paper startup and command smoke test:

```bash
./gradlew :plugin:paperSmoke
```

This starts a disposable Paper 1.21.11 server. It checks startup, command aliases,
command help, list options, flag order, compatible Modrinth downloads, explicit
reinstall, and bulk-update exclusions. It stops the server and removes the test
folder. It requires Bun and internet access.

The smoke test uses the local dev API at `http://localhost:3001` with
`-Dpluginportal.dev=true`. Run `make seed` and `make up` in the workspace first.
To use the production API instead, opt in explicitly:

```bash
./gradlew :plugin:paperSmoke -PsmokeApi=production
PP_SMOKE_API=production bun scripts/smoke-run-paper.ts --server-jar /path/to/server.jar
```

CI opts in to production because it has no local API.

To check an existing legacy Paper server JAR without changing its server folder:

```bash
JAVA_HOME=/path/to/compatible/jdk bun scripts/smoke-run-paper.ts --server-jar /path/to/server.jar
```

The script copies the server JAR and its adjacent Paperclip cache into a temporary
folder. It runs the same basic commands and a ViaVersion download from Hangar. Modrinth currently labels ViaVersion for 1.8.9,
so the legacy check uses Hangar metadata that explicitly includes 1.8.8. The modern-only
WorldGuard and Enchanted Timber checks do not run on the 1.8.8 path.

For a newer server JAR, specify its Minecraft version. Use `PAPER_JAVA_HOME` to
select the server JDK without changing the JDK used by Gradle:

```bash
PAPER_JAVA_HOME=/path/to/jdk25 bun scripts/smoke-run-paper.ts --server-jar /path/to/paper-26.2.jar --minecraft-version 26.2
```

The 26.x check uses Enchanted Timber's release channel. The 1.21.11 check uses beta.
For a server whose test plugin has no compatible release in the API, add
`--expect-incompatible`. This checks rejection without a JAR or tracking record,
then runs the read-only command checks. It skips successful install/update checks.
Do not report that mode as full install support. The 26.3 production API passed the full check after the version-table update
and marketplace metadata refresh.

The local API must contain compatible marketplace releases. The test does not
start or seed the API. Public builds use production unless the development JVM
property is set.

To check that an existing installation survives a JAR replacement:

```bash
PAPER_JAVA_HOME=/path/to/jdk21 bun scripts/smoke-in-place-upgrade.ts 3.8.7 --server-jar /path/to/paper.jar
```

This runs the released JAR first, installs four plugins and blacklists one, replaces
only Plugin Portal, then checks list, blacklist, update, uninstall, config and tracking
after restart. It uses the local API by default; set `PP_SMOKE_API=production` to use
production.

The built plugin JAR is written to `out/PluginPortal-<version>.jar`.
ProGuard removes unused library classes from it (`:distribution:shrinkJar`, run by
`shadowJar`). It does not rename or change our own code. If a library loads a class by
reflection, add a keep rule to `distribution/proguard-rules.pro`.

## Chat gallery

Use the chat gallery to review chat design from images. Run:

```bash
./gradlew :platforms:bukkit:chatGallery
```

The command runs real commands as an op player and as the console under MockBukkit. A loopback fake API answers them, so nothing leaves the machine. Each scenario's components go to `platforms/bukkit/build/chat-gallery/<scenario>.json`. `scripts/render-chat.py` then draws them as Minecraft Java chat in `platforms/bukkit/build/chat-gallery/png/`, with `index.png` as a contact sheet. Each image shows the chat, the hover and click targets, and each tooltip.

The renderer needs only Python 3. On first run it downloads the official client from Mojang into `.cache/minecraft-font/` (gitignored) for the font and tooltip textures. Do not commit those files. Set `MC_VERSION` to render with another client version. Add scenarios in `ChatGalleryCapture.kt` and fixtures in `FakePortalApi.kt`. `./gradlew test` skips the gallery.

## Full network integration

With this repository beside `plugin-portal-api/` and OrbStack running:

```bash
./gradlew :distribution:shadowJar
cd ../plugin-portal-api
bun run smoke:network
```

The smoke runner starts isolated MongoDB, Redis, Paper, Velocity, the API, and a local Durable Object relay. It uses disposable credentials and real catalog downloads. It checks linking, permissions, one-use tickets, offline handling, inventory, artifact hashes, deduplication, blacklist enforcement, updates, restarts, and removal. It cleans up only its own containers. Failure logs are retained in the printed temporary folder.

To use another local API in a container, pass both `-Dpluginportal.dev=true` and `-Dpluginportal.apiUrl=http://host.docker.internal:<port>`. Production builds ignore the override. Never use production credentials for smoke runs.

## Version Information

The current plugin version is defined in `gradle.properties`.

The build expands that version into both `plugin.yml` and `velocity-plugin.json`.

Plugin Portal now builds one public JAR:

```text
PluginPortal-<version>.jar
```

Local management is free. Paid network access is enforced by the hosted API and relay. Universal 4.x downloads are identical for every account; older releases retain their legacy download compatibility.

## Local Minecraft Panel

For a local Minecraft-hosting-style UI with console, file manager, and server controls, use the Crafty Controller helper:

```bash
./panel.ts up
```

It starts Crafty in Docker, prepares Paper/Leaf server imports with the current Plugin Portal jar, and creates the Crafty server records through Crafty's v2 API.

See `docs/CRAFTY_PANEL.md`.

## Release Upload

Release operators publish stable releases through the closed-source admin API after local gates pass:

```bash
ADMIN_API_KEY=... bun scripts/release-plugin-portal.ts --version <version> --api https://v3.pluginportal.link
```

The release script updates `gradle.properties`, runs `./gradlew clean test build`, verifies the JAR, starts a local Paper smoke server with `:plugin:runServer`, runs a Plugin Portal install smoke command, then uploads the JAR to the API.

Use `--dry-run` to run the gates without uploading.

## Pull Requests

Please include:

- The behavior changed.
- Any commands or features affected.
- Validation commands you ran.
- Known follow-up work.

Security issues should be reported privately as described in `SECURITY.md`.

## Documentation

Update `COMMANDS.md` when a command, permission, option, or configuration behavior
changes. Keep the hosted documentation consistent in the API/web repository.
Use short sentences, active voice, and one action per instruction. Use the same
term for the same thing. Keep literal command names and configuration keys exact.
These conventions follow the intent of ASD-STE100. Do not claim formal compliance
without checking its complete rules and dictionary.

Describe shipped behavior. Label planned or unsupported behavior explicitly.
Do not describe version selection or self-upgrade as Premium-only.
