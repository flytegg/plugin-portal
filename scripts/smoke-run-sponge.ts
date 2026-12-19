#!/usr/bin/env bun
/**
 * Sponge boot test, for every release of the experimental Sponge JAR. For the newest SpongeVanilla and the
 * newest SpongeNeo builds: start a disposable server with PluginPortal-Sponge-<version>.jar, search, install a
 * Sponge plugin from Modrinth (Chunky) and one from Ore (LocaleAPI), list, restart and check both loaded,
 * uninstall both, stop.
 *
 *   bun scripts/smoke-run-sponge.ts [--platform vanilla|neo|all] [--jar out/PluginPortal-Sponge-<version>.jar]
 *
 * Servers run in Docker (eclipse-temurin:25-jre) on the host network. The local dev API (http://localhost:3001,
 * with -Dpluginportal.dev=true) is the default; its catalog needs `make seed`, which imports Chunky and LocaleAPI.
 * PP_SMOKE_API=production tests against the production API instead. Downloads are cached in .cache/sponge-smoke.
 */
import { createHash } from "node:crypto";
import { existsSync } from "node:fs";
import { cp, mkdir, readdir, readFile, rm, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { spawn, type ChildProcessWithoutNullStreams } from "node:child_process";

const root = process.cwd();
const flag = (name: string) => {
  const i = process.argv.indexOf(name);
  return i >= 0 ? process.argv[i + 1] : undefined;
};
const smokeApi = process.env.PP_SMOKE_API?.trim() || "local";
if (!["local", "production"].includes(smokeApi)) throw new Error(`PP_SMOKE_API must be local or production, not ${smokeApi}`);
const development = smokeApi === "local";
const platforms = (flag("--platform") ?? "all") === "all" ? ["vanilla", "neo"] : [flag("--platform")!];
if (platforms.some((p) => p !== "vanilla" && p !== "neo")) throw new Error("--platform must be vanilla, neo or all");
const cache = resolve(root, ".cache/sponge-smoke");
const version = (await readFile(join(root, "gradle.properties"), "utf8")).match(/^projectVersion=(.+)$/m)?.[1];
const jar = resolve(flag("--jar") ?? join(root, "out", `PluginPortal-Sponge-${version}.jar`));
if (!existsSync(jar)) throw new Error(`${jar} is missing. Build it with ./gradlew :distribution-sponge:shadowJar.`);
const uid = `${process.getuid?.() ?? 1000}:${process.getgid?.() ?? 1000}`;
const SPONGE_DOWNLOADS = "https://dl-api.spongepowered.org/v2/groups/org.spongepowered/artifacts";

console.log(`Sponge smoke: ${jar}\nAPI: ${development ? "http://localhost:3001 (-Dpluginportal.dev=true)" : "production"}`);

/** The newest build of a Sponge artifact and its universal JAR. */
async function newestBuild(artifact: "spongevanilla" | "spongeneo") {
  const list = await (await fetch(`${SPONGE_DOWNLOADS}/${artifact}/versions?limit=1`)).json() as { artifacts: Record<string, { tagValues: Record<string, string> }> };
  const [name, build] = Object.entries(list.artifacts)[0]!;
  const detail = await (await fetch(`${SPONGE_DOWNLOADS}/${artifact}/versions/${name}`)).json() as { assets: { classifier: string; extension: string; downloadUrl: string; sha1: string }[] };
  const universal = detail.assets.find((a) => a.classifier === "universal" && a.extension === "jar")!;
  return { name, tags: build.tagValues, url: universal.downloadUrl, sha1: universal.sha1 };
}

async function download(url: string, path: string, sha1?: string) {
  if (existsSync(path)) return path;
  const response = await fetch(url);
  if (!response.ok) throw new Error(`${url} answered ${response.status}`);
  const bytes = new Uint8Array(await response.arrayBuffer());
  if (sha1 && createHash("sha1").update(bytes).digest("hex") !== sha1) throw new Error(`${url} does not match its SHA-1`);
  await mkdir(resolve(path, ".."), { recursive: true });
  await writeFile(path, bytes);
  return path;
}

const docker = (args: string[], options: { stdin?: boolean } = {}) =>
  spawn("docker", args, { stdio: [options.stdin ? "pipe" : "ignore", "pipe", "pipe"] }) as ChildProcessWithoutNullStreams;

/** Prepares a fresh server folder; the server's downloaded libraries stay in the cache. */
async function prepare(platform: string) {
  const run = join(cache, "runs", `${platform}-${Date.now()}`);
  await mkdir(join(run, "mods"), { recursive: true });
  await writeFile(join(run, "eula.txt"), "eula=true\n");
  await writeFile(join(run, "server.properties"), "server-ip=127.0.0.1\nserver-port=0\nonline-mode=false\n");
  await cp(jar, join(run, "mods", "PluginPortal-Sponge.jar"));
  if (platform === "vanilla") {
    const libraries = join(cache, "vanilla", "libraries");
    await mkdir(libraries, { recursive: true });
    const build = await newestBuild("spongevanilla");
    console.log(`SpongeVanilla ${build.name}`);
    await cp(await download(build.url, join(cache, "vanilla", `${build.name}.jar`), build.sha1), join(run, "server.jar"));
    return { run, libraries, build: build.name, command: ["java", "-Xmx2G", "-jar", "server.jar", "--nogui"] };
  }
  const build = await newestBuild("spongeneo");
  // The build name holds NeoForge's full version ("26.3-26.3.0.35-beta-21.0.0-RC2907"); the neoforge tag drops "-beta".
  const neoforge = build.name.slice(`${build.tags.minecraft}-`.length).replace(new RegExp(`-${build.tags.api}-RC\\d+$`), "");
  console.log(`SpongeNeo ${build.name} on NeoForge ${neoforge}`);
  await cp(await download(build.url, join(cache, "neo", `${build.name}.jar`), build.sha1), join(run, "mods", "spongeneo.jar"));
  const installed = join(cache, "neo", `neoforge-${neoforge}`);
  if (!existsSync(join(installed, "run.sh"))) {
    const installer = await download(`https://maven.neoforged.net/releases/net/neoforged/neoforge/${neoforge}/neoforge-${neoforge}-installer.jar`, join(installed, "installer.jar"));
    const install = docker(["run", "--rm", "--user", uid, "-e", "HOME=/server", "-v", `${installed}:/server`, "-w", "/server", "eclipse-temurin:25-jre", "java", "-jar", "installer.jar", "--installServer"]);
    if ((await new Promise<number>((done) => install.on("exit", (code) => done(code ?? 1)))) !== 0) throw new Error("NeoForge install failed");
    await rm(installer);
  }
  await cp(join(installed, "run.sh"), join(run, "run.sh"));
  await writeFile(join(run, "user_jvm_args.txt"), "-Xmx2G\n");
  return { run, libraries: join(installed, "libraries"), build: build.name, command: ["sh", "run.sh", "nogui"] };
}

class Server {
  output = "";
  private child: ChildProcessWithoutNullStreams;
  constructor(readonly name: string, run: string, libraries: string, command: string[]) {
    const [cmd, ...args] = command;
    // IPv4 first: NeoForge resolves localhost to ::1, and the dev API listens on 127.0.0.1.
    const jvm = development ? ["-e", "JAVA_TOOL_OPTIONS=-Dpluginportal.dev=true -Djava.net.preferIPv4Stack=true"] : [];
    // Locally, production Plugin Portal hosts point nowhere, so nothing reaches production by accident.
    const hosts = development ? ["v3.pluginportal.link", "pluginportal.link", "api.pluginportal.link"].flatMap((h) => ["--add-host", `${h}:127.0.0.2`]) : [];
    this.child = docker(["run", "-i", "--rm", "--name", name, "--network", "host", "--user", uid, "-e", "HOME=/server", ...jvm, ...hosts,
      "-v", `${run}:/server`, "-v", `${libraries}:/server/libraries`, "-w", "/server", "eclipse-temurin:25-jre", cmd!, ...args], { stdin: true });
    const append = (chunk: Buffer) => (this.output += chunk.toString());
    this.child.stdout.on("data", append);
    this.child.stderr.on("data", append);
  }
  send(line: string) {
    this.child.stdin.write(`${line}\n`);
  }
  async expect(pattern: RegExp, label: string, timeoutMs = 60_000, from = 0) {
    const started = Date.now();
    while (Date.now() - started < timeoutMs) {
      if (pattern.test(clean(this.output.slice(from)))) return;
      if (this.child.exitCode !== null) break;
      await Bun.sleep(250);
    }
    throw new Error(`${this.name}: no ${label}.\n${tail(this.output)}`);
  }
  async run(line: string, pattern: RegExp, label: string, timeoutMs = 60_000) {
    const from = this.output.length;
    this.send(line);
    await this.expect(pattern, label, timeoutMs, from);
  }
  stop() {
    this.send("stop");
    return new Promise<number>((done, fail) => {
      const timer = setTimeout(() => fail(new Error(`${this.name} did not stop.\n${tail(this.output)}`)), 90_000);
      this.child.on("exit", (code) => (clearTimeout(timer), done(code ?? 1)));
    });
  }
}

/** How each Sponge flavour logs a loaded plugin: SpongeVanilla lists ids, NeoForge lists each JAR. */
const loaded = (platform: string, id: string) =>
  platform === "vanilla" ? new RegExp(`Loaded plugin\\(s\\): \\[[^\\]]*\\b${id}\\b`) : new RegExp(`- ${id} \\(jar\\(mods/`);

async function smoke(platform: string) {
  const { run, libraries, build, command } = await prepare(platform);
  const name = `pp-sponge-smoke-${platform}`;
  let server = new Server(name, run, libraries, command);
  try {
    await server.expect(loaded(platform, "pluginportal"), "Plugin Portal in the loaded plugins", 600_000);
    await server.expect(/Done \(/, "startup", 300_000);
    await server.expect(/Plugin Portal on Sponge is experimental/, "the experimental notice");
    await server.run("pp search chunky", /Search results for "chunky"[\s\S]*Chunky/, "Chunky in the search results");
    await server.run("pp install Chunky", /Installed Chunky \S+ from Modrinth/, "a Chunky install from Modrinth", 120_000);
    await server.run("pp install LocaleAPI", /Installed LocaleAPI \S+ from Ore/, "a LocaleAPI install from Ore", 120_000);
    await server.run("pp list", /Chunky[\s\S]*LocaleAPI|LocaleAPI[\s\S]*Chunky/, "both plugins in the list");
    if ((await server.stop()) !== 0) throw new Error(`${name} stopped with an error.`);

    server = new Server(name, run, libraries, command);
    await server.expect(loaded(platform, "chunky"), "Chunky loaded after the restart", 600_000);
    await server.expect(loaded(platform, "localeapi"), "LocaleAPI loaded after the restart");
    await server.expect(/Done \(/, "startup", 300_000);
    await server.run("pp uninstall Chunky", /Uninstalled Chunky/, "Chunky removed");
    await server.run("pp uninstall LocaleAPI", /Uninstalled LocaleAPI/, "LocaleAPI removed");
    if ((await server.stop()) !== 0) throw new Error(`${name} stopped with an error.`);
    const left = (await readdir(join(run, "mods"))).filter((f) => f.startsWith("[PP]"));
    if (left.length) throw new Error(`${name}: ${left.join(", ")} still in mods/ after uninstall.`);
    console.log(`PASS ${platform} (${build})`);
    await rm(run, { recursive: true, force: true });
  } catch (error) {
    await server.stop().catch(() => docker(["rm", "-f", name]));
    console.error(`FAIL ${platform} (${build}); server folder kept at ${run}`);
    throw error;
  }
}

let failed = false;
for (const platform of platforms) {
  try {
    await smoke(platform);
  } catch (error) {
    failed = true;
    console.error(error instanceof Error ? error.message : error);
  }
}
process.exit(failed ? 1 : 0);

function clean(value: string) {
  return value.replace(/\x1B\[[0-?]*[ -/]*[@-~]/g, "");
}

function tail(value: string, lines = 60) {
  return clean(value).split(/\r?\n/).slice(-lines).join("\n");
}
