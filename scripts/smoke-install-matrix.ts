#!/usr/bin/env bun
// Install/update/uninstall and version-selection matrix against the LOCAL dev API.
// Each runtime runs a real server on this host (JDKs from mise), installs seeded catalog
// plugins and checks that Plugin Portal chose the newest build compatible with that
// platform and Minecraft version, or refused when none is compatible.
//
//   make seed && make up                          (workspace root: seed, then clear API cache)
//   bun scripts/smoke-install-matrix.ts [--runtime paper-1.21.11] [--api http://localhost:3001]
//
// The expected build is computed from the API's version list with a deliberately simple
// rule (newest by release date; without a channel the release channel, else beta, else any other
// channel; serverTypes the platform can run; exact Minecraft version or no version data). It does not reuse the plugin's
// selection code. A refusal must explain itself, not just say "No compatible version".
import { createHash } from "node:crypto";
import { spawn, spawnSync, type ChildProcessWithoutNullStreams } from "node:child_process";
import { cp, copyFile, mkdir, mkdtemp, readFile, readdir, rm, writeFile } from "node:fs/promises";
import { existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, resolve } from "node:path";

type Platform = "paper" | "purpur" | "folia" | "spigot" | "velocity";
type Runtime = { id: string; type: Platform; version: string; mc: string | null; java: 17 | 21 | 25; build?: number };
type Market = "MODRINTH" | "HANGAR" | "SPIGOTMC";
type Case = { market: Market; id: string; label: string; channel?: string };
type ApiVersion = {
  versionNumber: string; releasedAt: string; channel?: string; downloadURL?: string;
  mcVersions?: string[]; serverTypes: string[];
  artifacts?: { serverTypes: string[]; mcVersions?: string[]; downloadURL: string }[];
  dependencies?: { platformId: string; name: string }[];
};
type Build = { versionNumber: string; releasedAt: string; channel: string; serverTypes: string[]; mcVersions: string[] };
type Tracked = { name: string; version: string; platform: string; platformId: string; sha256: string; excludedFromUpdates?: boolean };
type Row = { runtime: string; scenario: string; status: "PASS" | "FAIL" | "SKIP"; chosen: string; expected: string; detail: string };

const RUNTIMES: Runtime[] = [
  { id: "paper-1.18.2", type: "paper", version: "1.18.2", mc: "1.18.2", java: 17 },
  { id: "paper-1.20.6", type: "paper", version: "1.20.6", mc: "1.20.6", java: 21 },
  { id: "paper-1.21.11", type: "paper", version: "1.21.11", mc: "1.21.11", java: 21 },
  { id: "paper-26.2", type: "paper", version: "26.2", mc: "26.2", java: 25, build: 34 },
  { id: "spigot-1.21.11", type: "spigot", version: "1.21.11", mc: "1.21.11", java: 21 },
  { id: "spigot-1.18.2", type: "spigot", version: "1.18.2", mc: "1.18.2", java: 17 },
  { id: "folia-1.21.11", type: "folia", version: "1.21.11", mc: "1.21.11", java: 21 },
  { id: "purpur-1.21.11", type: "purpur", version: "1.21.11", mc: "1.21.11", java: 21 },
  { id: "velocity-3.4.0", type: "velocity", version: "3.4.0", mc: null, java: 21, build: 563 },
];
// Server types each platform can actually load. Folia only loads Folia-marked plugins.
const RUNNABLE: Record<Platform, string[]> = {
  paper: ["paper", "spigot", "bukkit"],
  purpur: ["purpur", "paper", "spigot", "bukkit"],
  folia: ["folia"],
  spigot: ["spigot", "bukkit"],
  velocity: ["velocity"],
};
const CASES: Case[] = [
  { market: "MODRINTH", id: "P1OZGk5p", label: "ViaVersion" },
  { market: "MODRINTH", id: "DKY9btbd", label: "WorldGuard" },
  // Beta-only for most runtimes: without --channel it installs the newest beta and says so.
  { market: "MODRINTH", id: "FfpCagQb", label: "Enchanted Timber" },
  // ViaVersion has releases and newer betas: the default above installs a release; --channel beta forces a beta.
  { market: "MODRINTH", id: "P1OZGk5p", label: "ViaVersion", channel: "beta" },
  { market: "MODRINTH", id: "quLDfyDl", label: "SimpleClans" },
  // Lists Multiverse-Core as a required dependency on Modrinth: the hint names the exact project.
  { market: "MODRINTH", id: "8VMk6P0I", label: "Multiverse-Portals" },
  { market: "MODRINTH", id: "Q10irTG0", label: "Velocitab" },
  { market: "HANGAR", id: "MiniMOTD", label: "MiniMOTD" },
  { market: "SPIGOTMC", id: "6245", label: "PlaceholderAPI" },
];
// Required dependencies each case's JAR names; none of them is installed by the matrix.
const DEPENDENCIES: Record<string, string> = { WorldGuard: "WorldEdit", "Multiverse-Portals": "Multiverse-Core" };
// Installed at an exact older build, then updated: separate Bukkit and Velocity builds.
const UPDATE_CASE: Case = { market: "MODRINTH", id: "Vebnzrzj", label: "LuckPerms" };
const INSTALL_DONE = /\[FAILURE\][^\n]*|Downloaded .+ from (MODRINTH|HANGAR|SPIGOTMC)|No compatible version[^\n]*|cannot determine a download URL|incompatible with[^\n]*|is not available on[^\n]*|No plugins found|Download failed[^\n]*|already installed|Multiple compatible versions[^\n]*/i;
const UPDATE_DONE = /\[FAILURE\][^\n]*|Updated |already up to date|No compatible version[^\n]*|failed to update|Could not (?:find|refresh)[^\n]*|No plugins found/i;
const UNINSTALL_DONE = /has been deleted|No plugins found|Could not delete[^\n]*|failed[^\n]*/i;

const root = process.cwd();
const args = parseArgs(Bun.argv.slice(2));
assertLocalApi(args.api);
const pluginJar = resolve(args.jar);
if (!existsSync(pluginJar)) fail(`Missing ${pluginJar}; run ./gradlew :distribution:shadowJar first.`);
const rows: Row[] = [];
const versionCache = new Map<string, ApiVersion[]>();

for (const runtime of RUNTIMES.filter((runtime) => args.runtimes.length === 0 || args.runtimes.includes(runtime.id))) {
  try {
    await runRuntime(runtime);
  } catch (error) {
    rows.push({ runtime: runtime.id, scenario: "run", status: "FAIL", chosen: "-", expected: "-", detail: message(error) });
  }
}
printRows();
if (rows.some((row) => row.status === "FAIL")) process.exit(1);

async function runRuntime(runtime: Runtime) {
  console.log(`\n=== ${runtime.id} ===`);
  const serverJar = await resolveServerJar(runtime);
  const dir = await mkdtemp(join(tmpdir(), `pp-install-${runtime.id}-`));
  const velocity = runtime.type === "velocity";
  const cmd = velocity ? "ppv" : "pp";
  const dataDir = join(dir, "plugins", velocity ? "pluginportal" : "PluginPortal");
  const updateDir = velocity ? join(dataDir, "pending-updates") : join(dir, "plugins", "update");
  await prepareServer(runtime, serverJar, dir);
  let server = await startServer(runtime, dir);
  const row = (scenario: string, status: Row["status"], chosen: string, expected: string, detail: string) => {
    rows.push({ runtime: runtime.id, scenario, status, chosen, expected, detail });
    console.log(`[${status}] ${runtime.id} ${scenario}: chosen=${chosen} expected=${expected} ${detail}`);
  };
  const installed: Case[] = [];
  try {
    // 1. Fresh installs: newest compatible build, or a refusal.
    for (const plugin of CASES) {
      const versions = await apiVersions(plugin);
      const expected = newestCompatible(versions, runtime, plugin.channel);
      const scenario = `install ${plugin.label}${plugin.channel ? ` (${plugin.channel})` : ""}`;
      if (await trackedPlugin(dataDir, plugin)) {
        if (!plugin.channel) {
          row(scenario, "SKIP", "-", "-", "already installed by an earlier case");
          continue;
        }
        // An explicit channel reinstalls over the default-channel install.
        await server.command(`${cmd} uninstall ${plugin.id} --byId`, UNINSTALL_DONE, 60_000);
      }
      const result = await server.command(`${cmd} install ${plugin.id} --from ${plugin.market.toLowerCase()}${plugin.channel ? ` --channel ${plugin.channel}` : ""} --byId`, INSTALL_DONE, 150_000);
      const tracked = await trackedPlugin(dataDir, plugin);
      if (!tracked) {
        const refusal = lastLine(result, INSTALL_DONE);
        if (expected) row(scenario, "FAIL", "refused", describe(expected), `refused: ${refusal}`);
        else if (/No compatible version found/i.test(refusal)) row(scenario, "FAIL", "refused", "refuse with a reason", refusal);
        else row(scenario, "PASS", "refused", "refuse", refusal);
        continue;
      }
      installed.push(plugin);
      const chosen = matchBuild(versions, runtime, tracked.version);
      const problems = await fileProblems(dir, runtime, tracked, false);
      if (!expected) problems.push("expected a refusal: no build is compatible");
      else if (tracked.version !== expected.versionNumber) problems.push(`not the newest compatible build`);
      const notice = /no stable release for your server, so this is an? \w+/i.test(result);
      if (expected && !plugin.channel && expected.channel !== "release" && !notice) problems.push("no prerelease notice");
      if (notice && (plugin.channel || expected?.channel === "release")) problems.push("prerelease notice on a release or explicit channel");
      // The JAR names a dependency that is not installed. When the marketplace lists its project for this
      // version, the console prints the exact install by project ID; otherwise it prints a search.
      const dependency = DEPENDENCIES[plugin.label];
      if (dependency) {
        const listed = versions.find((version) => version.versionNumber === tracked.version)?.dependencies?.find((project) => project.name === dependency);
        const line = listed ? `${plugin.label} needs ${dependency}. Install it: /${cmd} install ${listed.platformId} --from ${plugin.market.toLowerCase()} --byId`
          : `${plugin.label} needs ${dependency}. Find it: /${cmd} search ${dependency}`;
        if (!result.includes(line)) problems.push(`no dependency line "${line}"`);
      }
      row(scenario, problems.length ? "FAIL" : "PASS", chosen ? describe(chosen) : `${tracked.version} (no compatible build has this number)`,
        expected ? describe(expected) : "refuse", problems.join("; "));
    }

    // 2. Update: install an exact older build, then update to the newest compatible one.
    const versions = await apiVersions(UPDATE_CASE);
    const builds = compatibleBuilds(versions, runtime).filter((build) => build.channel === "release");
    const newest = builds[0];
    const older = builds.find((build) => build.versionNumber !== newest?.versionNumber);
    let oldSha = "";
    if (!newest || !older) {
      row("update LuckPerms", "SKIP", "-", "-", "fewer than two compatible releases");
    } else {
      // The 3.x positional marketplace still works.
      await server.command(`${cmd} install ${UPDATE_CASE.id} ${UPDATE_CASE.market} --byId --version ${older.versionNumber}`, INSTALL_DONE, 150_000);
      const before = await trackedPlugin(dataDir, UPDATE_CASE);
      const exactProblems = before ? await fileProblems(dir, runtime, before, false) : ["exact install did not track the plugin"];
      if (before && before.version !== older.versionNumber) exactProblems.push("wrong exact version");
      row("exact older install LuckPerms", exactProblems.length ? "FAIL" : "PASS", before?.version ?? "refused", describe(older), exactProblems.join("; "));
      if (before) {
        installed.push(UPDATE_CASE);
        oldSha = before.sha256;
        const output = await server.command(`${cmd} update ${UPDATE_CASE.id} --byId`, UPDATE_DONE, 150_000);
        const after = await trackedPlugin(dataDir, UPDATE_CASE);
        const problems: string[] = [];
        if (!after || after.version !== newest.versionNumber) problems.push(`update result: ${lastLine(output, UPDATE_DONE)}`);
        if (after) problems.push(...await fileProblems(dir, runtime, after, true));
        const live = await liveJar(dir, before);
        if (!live || sha(await readFile(live)) !== oldSha) problems.push("live JAR changed before restart");
        row("update LuckPerms (staged)", problems.length ? "FAIL" : "PASS", after?.version ?? "-", describe(newest), problems.join("; "));
      }
    }

    // 3. Restart: staged update applied, tracking kept, plugins load (or are rejected by the server).
    const trackedBefore = await readTracked(dataDir);
    await server.stop();
    server = await startServer(runtime, dir);
    const trackedAfter = await readTracked(dataDir);
    const lost = trackedBefore.filter((plugin) => !trackedAfter.some((other) => other.platformId === plugin.platformId && other.version === plugin.version));
    const staged = await readdir(updateDir).catch(() => [] as string[]);
    const restartProblems: string[] = [];
    if (lost.length) restartProblems.push(`tracking lost: ${lost.map((plugin) => `${plugin.name} ${plugin.version}`).join(", ")}`);
    if (staged.some((file) => file.endsWith(".jar"))) restartProblems.push(`update still staged: ${staged.join(", ")}`);
    for (const plugin of trackedAfter.filter((plugin) => plugin.name !== "PluginPortal")) {
      const file = await liveJar(dir, plugin);
      if (!file) restartProblems.push(`${plugin.name}: no live JAR matches the tracked hash`);
    }
    row("restart: staging + tracking", restartProblems.length ? "FAIL" : "PASS", `${trackedAfter.length - 1} tracked`, `${trackedBefore.length - 1} tracked`, restartProblems.join("; "));
    // A missing dependency (WorldGuard needs WorldEdit) is not a selection problem; anything else is.
    const lines = server.output().split(/\r?\n/);
    const loadErrors = lines.flatMap((line, index) => {
      // Folia names the plugin, not the file, when it rejects a non-Folia JAR.
      const rejected = /\[PP\]/.test(line) && /could not load|not marked|error|incompatible|unsupported|invalid/i.test(line);
      if (!rejected && !/Error loading plugin: .*not marked as supporting Folia/i.test(line)) return [];
      const cause = lines.slice(index, index + 3).find((next) => /Exception|not marked|folia/i.test(next)) ?? "";
      return [{ line: `${line.trim()} ${cause.trim()}`, dependency: /UnknownDependencyException|missing dependency/i.test(cause) }];
    });
    const blocking = loadErrors.filter((error) => !error.dependency);
    row("restart: server load of installed JARs", blocking.length ? "FAIL" : "PASS", "-", "-",
      loadErrors.map((error) => (error.dependency ? "missing dependency only: " : "") + error.line).slice(0, 6).join(" | "));

    // 4. Uninstall everything installed, then restart and confirm it stays gone.
    for (const plugin of installed.filter((plugin, index) => installed.findIndex((other) => other.id === plugin.id) === index)) {
      const output = await server.command(`${cmd} uninstall ${plugin.id} --byId`, UNINSTALL_DONE, 60_000);
      const left = await trackedPlugin(dataDir, plugin);
      const files = (await readdir(join(dir, "plugins"))).filter((file) => file.startsWith("[PP]") && file.includes(`(${plugin.market})`) && file.toLowerCase().includes(plugin.label.toLowerCase().split(" ")[0]!));
      const problems = [...(left ? ["still tracked"] : []), ...(files.length ? [`files left: ${files.join(", ")}`] : [])];
      row(`uninstall ${plugin.label}`, problems.length ? "FAIL" : "PASS", "-", "-", problems.join("; ") || clean(lastLine(output, UNINSTALL_DONE)));
    }
    await server.stop();
    server = await startServer(runtime, dir);
    const finalTracked = (await readTracked(dataDir)).filter((plugin) => plugin.name !== "PluginPortal");
    const finalJars = (await readdir(join(dir, "plugins"))).filter((file) => file.startsWith("[PP]"));
    const finalProblems = [...finalTracked.map((plugin) => `tracked ${plugin.name}`), ...finalJars.map((file) => `file ${file}`)];
    row("restart after uninstall", finalProblems.length ? "FAIL" : "PASS", "-", "-", finalProblems.join("; "));
    const crash = portalErrors(server.output());
    row("no Plugin Portal errors", crash.length ? "FAIL" : "PASS", "-", "-", crash.slice(0, 5).join(" | "));
  } finally {
    await server.stop();
    await saveBootstrap(runtime, dir);
    if (!args.keepRuns) await rm(dir, { recursive: true, force: true });
    else console.log(`Kept ${dir}`);
  }
}

/** All runnable builds for this runtime, newest first. Hangar artifacts count as separate builds. */
function compatibleBuilds(versions: ApiVersion[], runtime: Runtime): Build[] {
  const runnable = RUNNABLE[runtime.type];
  return versions
    .flatMap((version) => (version.artifacts?.length ? version.artifacts : [version]).map((artifact) => ({
      versionNumber: version.versionNumber,
      releasedAt: version.releasedAt,
      channel: (version.channel ?? "release").toLowerCase(),
      serverTypes: artifact.serverTypes,
      mcVersions: artifact.mcVersions ?? version.mcVersions ?? [],
    })))
    .filter((build) => build.serverTypes.some((type) => runnable.includes(type)))
    .filter((build) => runtime.mc === null || build.mcVersions.length === 0 || build.mcVersions.includes(runtime.mc))
    .sort((left, right) => Date.parse(right.releasedAt) - Date.parse(left.releasedAt));
}

function newestCompatible(versions: ApiVersion[], runtime: Runtime, channel?: string): Build | undefined {
  const builds = compatibleBuilds(versions, runtime);
  if (channel) return builds.find((build) => build.channel === channel);
  // Without a channel: the newest release, else the newest beta, else the newest other prerelease.
  return builds.find((build) => build.channel === "release")
    ?? builds.find((build) => build.channel === "beta")
    ?? builds[0];
}

function matchBuild(versions: ApiVersion[], runtime: Runtime, versionNumber: string) {
  return compatibleBuilds(versions, runtime).find((build) => build.versionNumber === versionNumber);
}

function describe(build: Build) {
  const mc = build.mcVersions.length > 4 ? `${build.mcVersions.slice(0, 2).join(",")}..${build.mcVersions.at(-1)} (${build.mcVersions.length})` : build.mcVersions.join(",") || "none";
  return `${build.versionNumber} [${build.channel}; ${build.serverTypes.join(",")}; mc ${mc}]`;
}

/** The managed JAR must sit in the right folder, match the tracked hash, and carry this platform's descriptor. */
async function fileProblems(dir: string, runtime: Runtime, tracked: Tracked, staged: boolean): Promise<string[]> {
  const velocity = runtime.type === "velocity";
  const folder = staged ? (velocity ? join(dir, "plugins", "pluginportal", "pending-updates") : join(dir, "plugins", "update")) : join(dir, "plugins");
  const name = `[PP] ${tracked.name.replace(/[/\\]/g, "")} (${tracked.platform}).jar`;
  const path = join(folder, name);
  if (!existsSync(path)) return [`${name} missing from ${folder.slice(dir.length + 1)}`];
  const problems: string[] = [];
  if (sha(await readFile(path)) !== tracked.sha256) problems.push("file hash differs from plugins.json");
  const entries = unzip(["-Z1", path]).split("\n");
  if (velocity && !entries.includes("velocity-plugin.json")) problems.push("JAR has no velocity-plugin.json");
  if (!velocity && !entries.includes("plugin.yml") && !entries.includes("paper-plugin.yml")) problems.push("JAR has no plugin.yml");
  if (runtime.type === "folia") {
    const descriptor = unzip(["-p", path, "plugin.yml"]) + unzip(["-p", path, "paper-plugin.yml"]);
    if (!/^folia-supported:\s*true/m.test(descriptor)) problems.push("JAR is not marked folia-supported");
  }
  return problems;
}

async function liveJar(dir: string, tracked: Tracked) {
  const folder = join(dir, "plugins");
  for (const file of await readdir(folder)) {
    if (file.endsWith(".jar") && sha(await readFile(join(folder, file))) === tracked.sha256) return join(folder, file);
  }
  return undefined;
}

async function readTracked(dataDir: string): Promise<Tracked[]> {
  const text = await readFile(join(dataDir, "plugins.json"), "utf8").catch(() => "");
  return text.trim() ? JSON.parse(text) : [];
}

async function trackedPlugin(dataDir: string, plugin: Case) {
  return (await readTracked(dataDir)).find((tracked) => tracked.platform === plugin.market && tracked.platformId === plugin.id);
}

async function apiVersions(plugin: Case): Promise<ApiVersion[]> {
  const key = `${plugin.market}:${plugin.id}`;
  const cached = versionCache.get(key);
  if (cached) return cached;
  const versions: ApiVersion[] = [];
  for (let offset = 0; ; offset += 500) {
    const response = await fetch(`${args.api}/versions/platform/${plugin.market.toLowerCase()}/${plugin.id}?limit=500&offset=${offset}`);
    if (!response.ok) throw new Error(`Local API has no ${plugin.label} (${response.status}); run make seed`);
    const page = await response.json() as { versions: ApiVersion[]; pagination: { hasMore: boolean } };
    versions.push(...page.versions);
    if (!page.pagination.hasMore) break;
  }
  versionCache.set(key, versions);
  return versions;
}

async function prepareServer(runtime: Runtime, serverJar: string, dir: string) {
  await mkdir(join(dir, "plugins"), { recursive: true });
  await copyFile(serverJar, join(dir, "server.jar"));
  await copyFile(pluginJar, join(dir, "plugins", "PluginPortal.jar"));
  // Reuse Paperclip's patched server and libraries from an earlier run.
  const bootstrap = join(root, ".cache", "server-bootstrap", runtime.id);
  for (const folder of ["cache", "libraries", "versions", "bundler"]) {
    if (existsSync(join(bootstrap, folder))) await cp(join(bootstrap, folder), join(dir, folder), { recursive: true });
  }
  if (runtime.type === "velocity") {
    const port = await freePort();
    await writeFile(join(dir, "velocity.toml"), `config-version = "2.7"\nbind = "127.0.0.1:${port}"\nmotd = "Plugin Portal smoke"\nonline-mode = false\nplayer-info-forwarding-mode = "NONE"\n[servers]\nlobby = "127.0.0.1:1"\ntry = ["lobby"]\n[forced-hosts]\n`);
  } else {
    await writeFile(join(dir, "eula.txt"), "eula=true\n");
    await writeFile(join(dir, "server.properties"), `server-ip=127.0.0.1\nserver-port=${await freePort()}\nonline-mode=false\nview-distance=2\nsimulation-distance=2\nlevel-type=flat\ngenerate-structures=false\n`);
  }
}

async function saveBootstrap(runtime: Runtime, dir: string) {
  const bootstrap = join(root, ".cache", "server-bootstrap", runtime.id);
  for (const folder of ["cache", "libraries", "versions", "bundler"]) {
    if (existsSync(join(dir, folder)) && !existsSync(join(bootstrap, folder))) {
      await mkdir(bootstrap, { recursive: true });
      await cp(join(dir, folder), join(bootstrap, folder), { recursive: true });
    }
  }
}

type Server = { output: () => string; command: (line: string, done: RegExp, timeoutMs: number) => Promise<string>; stop: () => Promise<void> };

async function startServer(runtime: Runtime, dir: string): Promise<Server> {
  const java = join(javaHome(runtime.java), "bin", "java");
  const child: ChildProcessWithoutNullStreams = spawn(java, [
    "-Xmx1G", "-Dpluginportal.dev=true", `-Dpluginportal.apiUrl=${args.api}`, "-jar", "server.jar",
    ...(runtime.type === "velocity" ? [] : ["nogui"]),
  ], { cwd: dir, stdio: ["pipe", "pipe", "pipe"] });
  let output = "";
  const append = (chunk: Buffer) => {
    output += chunk.toString();
    if (args.verbose) process.stdout.write(chunk);
  };
  child.stdout.on("data", append);
  child.stderr.on("data", append);
  const exited = new Promise<void>((resolve) => child.once("exit", () => resolve()));
  const waitFor = async (pattern: RegExp, from: number, timeoutMs: number, label: string) => {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
      const text = clean(output.slice(from));
      if (pattern.test(text)) return text;
      if (child.exitCode !== null) throw new Error(`${runtime.id} exited during ${label}:\n${tail(output)}`);
      await Bun.sleep(250);
    }
    throw new Error(`Timed out waiting for ${label}:\n${tail(output)}`);
  };
  await waitFor(/Done \(/, 0, 400_000, "startup");
  const crash = portalErrors(output);
  if (crash.length) throw new Error(`Plugin Portal failed to start on ${runtime.id}:\n${crash.join("\n")}`);
  return {
    output: () => clean(output),
    async command(line, done, timeoutMs) {
      const from = output.length;
      console.log(`> ${line}`);
      child.stdin.write(`${line}\n`);
      await waitFor(done, from, timeoutMs, line);
      await Bun.sleep(500); // let plugins.json and the user-facing message settle
      return clean(output.slice(from));
    },
    async stop() {
      if (child.exitCode !== null) return;
      child.stdin.write(runtime.type === "velocity" ? "end\n" : "stop\n");
      const timer = setTimeout(() => child.kill("SIGKILL"), 90_000);
      await exited;
      clearTimeout(timer);
    },
  };
}

function portalErrors(output: string) {
  return clean(output).split(/\r?\n/).filter((line) =>
    /Error occurred while enabling PluginPortal|Unable to load plugin pluginportal|NoClassDefFoundError|NoSuchMethodError|ClassCastException|PluginPortal[^\n]*Exception/i.test(line));
}

async function resolveServerJar(runtime: Runtime) {
  const cacheDir = join(root, ".cache", "mcjars");
  const path = join(cacheDir, `${runtime.type}-${runtime.version}-${runtime.build ?? "latest"}.jar`);
  if (existsSync(path)) return path;
  await mkdir(cacheDir, { recursive: true });
  const metadata = await (await fetch(`https://mcjars.app/api/v1/builds/${runtime.type}/${runtime.version}`)).json() as { builds: { buildNumber: number; jarUrl: string }[] };
  const build = runtime.build ? metadata.builds.find((candidate) => candidate.buildNumber === runtime.build) : metadata.builds[0];
  if (!build?.jarUrl) throw new Error(`No MCJars build for ${runtime.id}`);
  console.log(`Downloading ${build.jarUrl}`);
  await Bun.write(path, await (await fetch(build.jarUrl)).arrayBuffer());
  return path;
}

function javaHome(version: number) {
  const result = spawnSync("bash", ["-lc", `mise where java@${version}`], { encoding: "utf8" });
  const home = result.stdout.trim().split("\n").at(-1);
  if (result.status !== 0 || !home) fail(`Java ${version} is not installed through mise.`);
  return home;
}

async function freePort() {
  const listener = Bun.listen({ hostname: "127.0.0.1", port: 0, socket: { data() {} } });
  const port = listener.port;
  listener.stop(true);
  return port;
}

function assertLocalApi(api: string) {
  const host = new URL(api).hostname;
  if (!["localhost", "127.0.0.1"].includes(host)) fail(`Refusing to run against ${api}: this matrix only targets the local dev API.`);
}

function parseArgs(values: string[]) {
  const parsed = { api: "http://localhost:3001", runtimes: [] as string[], jar: "", keepRuns: false, verbose: false };
  for (let index = 0; index < values.length; index++) {
    const value = values[index];
    if (value === "--api") parsed.api = values[++index] ?? parsed.api;
    else if (value === "--runtime") parsed.runtimes.push(values[++index] ?? "");
    else if (value === "--jar") parsed.jar = values[++index] ?? "";
    else if (value === "--keep-runs") parsed.keepRuns = true;
    else if (value === "--verbose") parsed.verbose = true;
    else if (value === "--help" || value === "-h") {
      console.log(`Usage: bun scripts/smoke-install-matrix.ts [--runtime <id>]... [--api http://localhost:3001] [--jar <PluginPortal.jar>] [--keep-runs] [--verbose]\nRuntimes: ${RUNTIMES.map((runtime) => runtime.id).join(", ")}`);
      process.exit(0);
    } else fail(`Unknown argument: ${value}`);
  }
  for (const id of parsed.runtimes) if (!RUNTIMES.some((runtime) => runtime.id === id)) fail(`Unknown runtime: ${id}`);
  if (!parsed.jar) {
    const version = spawnSync("sed", ["-n", "s/^projectVersion=//p", join(root, "gradle.properties")], { encoding: "utf8" }).stdout.trim();
    parsed.jar = join(root, "out", `PluginPortal-${version}.jar`);
  }
  parsed.api = parsed.api.replace(/\/$/, "");
  return parsed;
}

function printRows() {
  console.log("\nInstall matrix:");
  for (const row of rows) console.log(`${row.status}\t${row.runtime}\t${row.scenario}\tchosen=${row.chosen}\texpected=${row.expected}${row.detail ? `\t${row.detail}` : ""}`);
}

function unzip(argv: string[]) {
  return spawnSync("unzip", argv, { encoding: "utf8" }).stdout ?? "";
}

function sha(bytes: Buffer) {
  return createHash("sha256").update(bytes).digest("hex");
}

function lastLine(text: string, pattern: RegExp) {
  return clean(text).split(/\r?\n/).reverse().find((line) => pattern.test(line))?.trim() ?? "";
}

function clean(value: string) {
  return value.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g, "");
}

function tail(value: string, lines = 60) {
  return clean(value).split(/\r?\n/).slice(-lines).join("\n");
}

function message(error: unknown) {
  return error instanceof Error ? error.message : String(error);
}

function fail(text: string): never {
  console.error(text);
  process.exit(1);
}
