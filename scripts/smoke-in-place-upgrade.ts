#!/usr/bin/env bun
// In-place upgrade smoke: run a released Plugin Portal JAR on a disposable Paper server,
// install and blacklist plugins with it, then replace only the Plugin Portal JAR with the
// current build and check that every setting and tracked plugin survives.
//
//   bun scripts/smoke-in-place-upgrade.ts [previous=3.8.7] [current=gradle projectVersion] [--server-jar <paper.jar>]
//
// The local dev API (http://localhost:3001, -Dpluginportal.dev=true) is the default; it needs
// `make up` and `make seed`. PP_SMOKE_API=production uses the production API instead. --dev is
// accepted for old scripts. With PAPER_JAVA_HOME the server runs on that JDK; otherwise in Docker.
import { createWriteStream, existsSync } from "node:fs";
import { copyFile, mkdir, mkdtemp, readFile, readdir, rm, unlink, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, join, resolve } from "node:path";
import { spawn, type ChildProcessWithoutNullStreams } from "node:child_process";
import { pipeline } from "node:stream/promises";

const root = process.cwd();
const smokeApi = process.env.PP_SMOKE_API?.trim() || "local";
if (!["local", "production"].includes(smokeApi)) throw new Error(`PP_SMOKE_API must be local or production, not ${smokeApi}`);
const development = smokeApi === "local";
console.log(`Upgrade smoke API: ${development ? "http://localhost:3001 (-Dpluginportal.dev=true)" : "production"}`);
const positional = process.argv.slice(2).filter((argument, index, all) => !argument.startsWith("--") && all[index - 1] !== "--server-jar");
const serverJarIndex = process.argv.indexOf("--server-jar");
const suppliedServerJar = serverJarIndex >= 0 ? process.argv[serverJarIndex + 1] : undefined;
if (serverJarIndex >= 0 && !suppliedServerJar) throw new Error("--server-jar requires a path");
const previousVersion = positional[0] ?? "3.8.7";
const currentVersion = positional[1]
  ?? (await readFile(join(root, "gradle.properties"), "utf8")).match(/^projectVersion=(.+)$/m)?.[1]?.trim();
if (!currentVersion) throw new Error("Pass the current version or run from the plugin repository root.");
const currentJar = process.env.PLUGIN_PORTAL_JAR
  ? resolve(process.env.PLUGIN_PORTAL_JAR)
  : join(root, "out", `PluginPortal-${currentVersion}.jar`);
const cacheDir = join(root, ".cache", "upgrade-smoke");
const previousJar = join(cacheDir, `PluginPortal-${previousVersion}.jar`);
const paperJar = join(cacheDir, "paper-1.21.11.jar");
// The seeded ViaVersion build is not tagged for Spigot, so Spigot runs use Multiverse-Core.
const spigot = /spigot/i.test(basename(suppliedServerJar ?? ""));
const kept = spigot ? { id: "3wmN97b8", name: "Multiverse-Core" } : { id: "P1OZGk5p", name: "ViaVersion" };
const runDirectory = await mkdtemp(join(tmpdir(), "plugin-portal-upgrade-"));

type Tracked = { entryId?: string; name?: string; platformId?: string; platform?: string; version?: string; excludedFromUpdates?: boolean };

if (!existsSync(currentJar)) throw new Error(`Missing ${currentJar}; build the plugin first.`);
await mkdir(cacheDir, { recursive: true });
await downloadPreviousRelease();
if (!suppliedServerJar) await downloadPaper();
await mkdir(join(runDirectory, "plugins"), { recursive: true });
await copyFile(suppliedServerJar ?? paperJar, join(runDirectory, "server.jar"));
await copyFile(previousJar, join(runDirectory, "plugins", basename(previousJar)));
await writeFile(join(runDirectory, "eula.txt"), "eula=true\n");
await writeFile(join(runDirectory, "server.properties"), "server-ip=127.0.0.1\nonline-mode=false\nserver-port=0\nlevel-type=flat\n");

try {
  const previous = await startServer();
  try {
    await expect(previous, new RegExp(`Enabling PluginPortal v${escape(previousVersion)}`), "released plugin startup");
    for (const [command, name, marketplace] of [
      [`pp install ${kept.id} MODRINTH --byId`, kept.name, "MODRINTH"],
      ["pp install Vebnzrzj MODRINTH --byId", "LuckPerms", "MODRINTH"],
      // A pinned older build, so the upgraded plugin has a real update to install.
      ["pp install DKY9btbd MODRINTH --byId --version 7.0.15", "WorldGuard", "MODRINTH"],
      ["pp install 6245 SPIGOTMC --byId", "PlaceholderAPI", "SPIGOTMC"],
    ]) {
      await run(previous, command, new RegExp(`Downloaded ${name} from ${marketplace}|Successfully installed ${name}`, "i"), `released install of ${name}`, 75_000);
    }
    await run(previous, "pp blacklist LuckPerms", /LuckPerms is now blacklisted/i, "released blacklist");
  } finally {
    await previous.stop();
    assertHealthy(previous.output());
  }

  const portalDir = join(runDirectory, "plugins", "PluginPortal");
  const dataFile = join(portalDir, "plugins.json");
  const before = JSON.parse(await readFile(dataFile, "utf8")) as Tracked[];
  for (const name of [kept.name, "LuckPerms", "WorldGuard", "PlaceholderAPI"]) {
    if (!before.find((plugin) => plugin.name === name)?.platformId) throw new Error(`Released plugin did not persist ${name} before upgrade.`);
  }
  if (!before.find((plugin) => plugin.name === "LuckPerms")?.excludedFromUpdates) throw new Error("Released blacklist was not saved.");

  // Seed legacy settings in the text the released plugin wrote, so its comments stay in place.
  let legacyConfig = await readFile(join(portalDir, "config.yml"), "utf8");
  if (!legacyConfig.includes("# Platforms listed here")) throw new Error("Released config.yml has no comments to preserve.");
  legacyConfig = legacyConfig
    .replace(/^ {2}Disabled: \[\]$/m, "  Disabled:\n  - HANGAR")
    .replace(/^(Telemetry:\n(?: {2}#.*\n)*) {2}Enabled: true$/m, "$1  Enabled: false");
  legacyConfig += "Dashboard:\n  AllowWrites: true\nAuthentication:\n  ApiKey: migration-config-fixture\nMigrationMarker: keep-custom-settings\n";
  await writeFile(join(portalDir, "config.yml"), legacyConfig);
  await writeFile(join(portalDir, "mclicense.txt"), "migration-disk-fixture");
  const externalSettings = "plugins:\n  fixture:\n    source: github:ViaVersion/ViaVersion\n    asset: '^ViaVersion.*\\.jar$'\n    updates: disabled\n";
  await writeFile(join(portalDir, "external-plugins.yml"), externalSettings);
  const pluginData = join(runDirectory, "plugins", kept.name, "migration-state.txt");
  await mkdir(join(runDirectory, "plugins", kept.name), { recursive: true });
  await writeFile(pluginData, "keep-plugin-data");

  for (const file of await readdir(join(runDirectory, "plugins"))) {
    if (/^PluginPortal(?:Premium)?-.*\.jar$/i.test(file)) await unlink(join(runDirectory, "plugins", file));
  }
  await rm(join(runDirectory, "plugins", "update"), { recursive: true, force: true });
  await copyFile(currentJar, join(runDirectory, "plugins", basename(currentJar)));

  const current = await startServer();
  try {
    await expect(current, new RegExp(`Enabling PluginPortal v${escape(currentVersion)}`), "upgraded plugin startup");
    const list = await run(current, "pp list --full", /LuckPerms[\s\S]*WorldGuard/i, "preserved managed plugin list");
    for (const name of ["LuckPerms", "PlaceholderAPI", kept.name, "WorldGuard"]) {
      if (!list.includes(name)) throw new Error(`pp list lost ${name} after the upgrade.\n${list}`);
    }
    // These plugins loaded from the JARs 3.x installed, so nothing waits on a restart.
    for (const name of ["LuckPerms", kept.name]) {
      if (new RegExp(`${name}[^\\n]*restart to apply`).test(list)) throw new Error(`${name} reports a pending restart right after the upgrade.\n${list}`);
    }
    await run(current, "pp blacklist", /blacklisted[\s\S]*LuckPerms/i, "preserved blacklist");
    await run(current, "pp updateAll", /LuckPerms skipped: excluded with \/pp blacklist/i, "blacklist honoured by updateAll", 75_000);
    await run(current, "pp update WorldGuard", /Updated WorldGuard: 7\.0\.15 →/i, "update of a 3.x install", 75_000);
    await run(current, "pp uninstall PlaceholderAPI", /PlaceholderAPI has been deleted/i, "uninstall of a 3.x install");
  } finally {
    await current.stop();
    assertHealthy(current.output());
  }

  const after = JSON.parse(await readFile(dataFile, "utf8")) as Tracked[];
  for (const name of [kept.name, "LuckPerms", "WorldGuard"]) {
    const old = before.find((plugin) => plugin.name === name)!;
    const saved = after.find((plugin) => plugin.name === name);
    if (!saved || saved.platformId !== old.platformId || saved.platform !== old.platform || (old.entryId && saved.entryId !== old.entryId)) {
      throw new Error(`${name} tracking identity changed after upgrade: ${JSON.stringify(old)} -> ${JSON.stringify(saved)}`);
    }
  }
  if (after.find((plugin) => plugin.name === kept.name)?.version !== before.find((plugin) => plugin.name === kept.name)?.version) throw new Error(`${kept.name} version changed without an update`);
  if (after.find((plugin) => plugin.name === "WorldGuard")?.version === "7.0.15") throw new Error("WorldGuard update was not recorded");
  if (after.some((plugin) => plugin.name === "PlaceholderAPI")) throw new Error("PlaceholderAPI is still tracked after uninstall");
  if (!after.find((plugin) => plugin.name === "LuckPerms")?.excludedFromUpdates) throw new Error("Blacklist did not survive the upgrade");

  const migratedText = await readFile(join(portalDir, "config.yml"), "utf8");
  const migrated = Bun.YAML.parse(migratedText) as any;
  if (!migratedText.includes("# Platforms listed here")) throw new Error("Upgrade removed config.yml comments");
  if (migrated.Telemetry?.Enabled !== false || migrated.Authentication?.ApiKey !== "migration-config-fixture" || migrated.MigrationMarker !== "keep-custom-settings") throw new Error("Legacy config or disk key precedence did not survive");
  if (JSON.stringify(migrated.DownloadPlatforms?.Disabled) !== '["HANGAR"]') throw new Error("Disabled download platforms did not survive");
  if (migrated.Dashboard || migrated.RemoteControl?.AllowWrites !== false) throw new Error("Legacy approval widened remote control during migration");
  if (await readFile(join(portalDir, "external-plugins.yml"), "utf8") !== externalSettings || await readFile(pluginData, "utf8") !== "keep-plugin-data" || await readFile(join(portalDir, "mclicense.txt"), "utf8") !== "migration-disk-fixture") throw new Error("External settings, plugin data or disk key changed");
  if (await Bun.file(join(portalDir, "network-node.json")).exists()) throw new Error("Legacy keys automatically claimed this server");

  console.log(`In-place upgrade smoke passed: released ${previousVersion} state survived the ${currentVersion} JAR replacement.`);
} finally {
  await rm(runDirectory, { recursive: true, force: true });
}

async function startServer() {
  const javaArgs = ["-Xms1G", "-Xmx2G", ...(development ? ["-Dpluginportal.dev=true"] : []), "-jar", "server.jar", "--nogui"];
  const child = process.env.PAPER_JAVA_HOME
    ? spawn(join(process.env.PAPER_JAVA_HOME, "bin", "java"), javaArgs, { cwd: runDirectory, stdio: ["pipe", "pipe", "pipe"] })
    : spawn("docker", [
      "run", "--rm", "-i", "-v", `${runDirectory}:/server`, "-w", "/server",
      // The local API listens on the host's localhost.
      ...(development ? ["--network", "host"] : []),
      ...(process.platform === "linux" ? ["--user", `${process.getuid!()}:${process.getgid!()}`] : []),
      "eclipse-temurin:21-jre", "java", ...javaArgs,
    ], { stdio: ["pipe", "pipe", "pipe"] });
  let output = "";
  child.stdout.on("data", (chunk) => output += chunk.toString());
  child.stderr.on("data", (chunk) => output += chunk.toString());
  const server = {
    output: () => output,
    write: (command: string) => child.stdin.write(`${command}\n`),
    stop: async () => {
      if (child.exitCode !== null) return;
      child.stdin.write("stop\n");
      await waitForExit(child, 45_000);
    },
  };
  await expect(server, /Done \(/, "Paper startup", 180_000);
  assertHealthy(output);
  return server;
}

/** Sends a command and returns the console output it produced. */
async function run(server: Awaited<ReturnType<typeof startServer>>, command: string, pattern: RegExp, label: string, timeoutMs = 30_000) {
  const start = server.output().length;
  server.write(command);
  const since = () => clean(server.output().slice(start));
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    if (pattern.test(since())) {
      await Bun.sleep(500);
      return since();
    }
    await Bun.sleep(200);
  }
  throw new Error(`Timed out waiting for ${label}.\n${tail(server.output())}`);
}

async function expect(server: { output: () => string }, pattern: RegExp, label: string, timeoutMs = 30_000) {
  const started = Date.now();
  while (Date.now() - started < timeoutMs) {
    if (pattern.test(clean(server.output()))) return;
    await Bun.sleep(200);
  }
  throw new Error(`Timed out waiting for ${label}.\n${tail(server.output())}`);
}

function assertHealthy(output: string) {
  const value = clean(output);
  if (/Error occurred while enabling PluginPortal|Could not load ['"]?plugins[\\/]PluginPortal|PluginPortal[^\n]*(?:NullPointerException|NoClassDefFoundError)/i.test(value)) {
    throw new Error(`PluginPortal failed during upgrade smoke.\n${tail(value)}`);
  }
  // The seeded local catalog has no Plugin Portal entry, so the self-entry lookup fails there only.
  const errors = value.split(/\r?\n/).filter((line) => /(?:ERROR|SEVERE)\]: \[PluginPortal\]/.test(line))
    .filter((line) => !(development && /Failed to load plugin with EID: 68813756d1528bfc8a6782f6/.test(line)));
  if (errors.length) throw new Error(`PluginPortal logged errors during upgrade smoke:\n${errors.join("\n")}`);
}

async function downloadPreviousRelease() {
  if (existsSync(previousJar)) return;
  const versions = await fetch("https://api.modrinth.com/v2/project/5qkQnnWO/version").then((response) => response.json()) as Array<{
    version_number: string;
    files: Array<{ url: string; primary: boolean }>;
  }>;
  const release = versions.find((candidate) => candidate.version_number === previousVersion);
  const url = release?.files.find((file) => file.primary)?.url ?? release?.files[0]?.url;
  if (!url) throw new Error(`Could not find released PluginPortal ${previousVersion}.`);
  await download(url, previousJar);
}

async function downloadPaper() {
  if (existsSync(paperJar)) return;
  const metadata = await fetch("https://mcjars.app/api/v1/builds/paper/1.21.11").then((response) => response.json()) as {
    builds: Array<{ jarUrl: string }>;
  };
  const url = metadata.builds[0]?.jarUrl;
  if (!url) throw new Error("Could not resolve Paper 1.21.11.");
  await download(url, paperJar);
}

async function download(url: string, destination: string) {
  const response = await fetch(url);
  if (!response.ok || !response.body) throw new Error(`Download failed with HTTP ${response.status}.`);
  await pipeline(response.body, createWriteStream(destination));
}

function waitForExit(child: ChildProcessWithoutNullStreams, timeoutMs: number) {
  if (child.exitCode !== null) return Promise.resolve(child.exitCode);
  return new Promise<number>((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error("Timed out waiting for Paper to stop.")), timeoutMs);
    child.once("exit", (code) => {
      clearTimeout(timeout);
      resolve(code ?? 1);
    });
  });
}

function clean(value: string) {
  return value.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g, "");
}

function tail(value: string, lines = 80) {
  return clean(value).split(/\r?\n/).slice(-lines).join("\n");
}

function escape(value: string) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");
}
