package gg.flyte.pluginportal.bootstrap;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.jar.JarFile;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Plugin Portal's own updater. It runs before the rest of Plugin Portal loads, uses only the JDK, and
 * catches everything, so a release that crashes later (Kotlin, commands, network) can still be replaced.
 *
 * <p>Steps: fetch {@code /v4/self}, check one Ed25519 signature against the keys built into this JAR,
 * parse the manifest, refuse one older than the newest this install accepted, decide, download, check size
 * and SHA-256, and move the JAR into place in one step. The API is never trusted: it only serves bytes the
 * release keys signed, and can't serve old signed bytes again.
 *
 * <p>Rollback: {@link #enabling} writes a start marker right before the rest of Plugin Portal enables and
 * {@link #started} clears it. The second failed start in a row stages back the JAR that last started:
 * {@link #failed} does it at once when enabling throws, {@link #boot} on the next start when the server died
 * while enabling. A server stopped before Plugin Portal enables (world loading, another plugin) doesn't count.
 */
public final class SelfUpdate {
    /**
     * Release keys trusted by every build: key ID to base64 SPKI Ed25519 public key. One valid signature
     * from any of them is enough. Each person keeps their own private key ({@code bun run release:keygen});
     * to retire one, ship a release signed by another key that no longer lists it.
     */
    public static final Map<String, String> RELEASE_KEYS = Map.of(
            "dawson-2026", "MCowBQYDK2VwAyEADJGl0OQG7rshRkmv/wl8xomzEG3FTKt/FbbNwwJBe9M=",
            "stephen-2026", "MCowBQYDK2VwAyEAlt3aQKVf+RdeVnuSf8wnp4zoiH35xSS5mEZS1LdaEl0=");
    /** Trusted only with -Dpluginportal.dev=true. Its private key is a local development key. */
    public static final Map<String, String> DEV_KEYS = Map.of("dev-2026", "MCowBQYDK2VwAyEAr2ko0B8ttuORWLqKnH77EvB/G3uTj2RElkI4g5sMhEw=");

    static final String PRODUCTION_API = "https://api.pluginportal.link";
    static final String DEV_API = "http://localhost:3001";
    static final int MAX_MANIFEST_BYTES = 1 << 20;
    static final long MAX_JAR_BYTES = 64L << 20;
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern VERSION = Pattern.compile("[0-9A-Za-z.+-]{1,64}");
    /** Each platform's main class, as its descriptor must name it. */
    static final String BUKKIT_MAIN = "gg.flyte.pluginportal.plugin.PluginPortal";
    static final String VELOCITY_MAIN = "gg.flyte.pluginportal.velocity.VelocityPluginPortal";
    static final String SPONGE_MAIN = "gg.flyte.pluginportal.sponge.SpongePluginPortal";
    /** Classes the main class runs before the rest of Plugin Portal: they must load for rollback and updates to work. */
    private static final String BOOTSTRAP_CLASSES = "gg/flyte/pluginportal/bootstrap/";
    /** Failed starts in a row before the JAR that last started is restored. */
    static final int FAILED_STARTS_BEFORE_ROLLBACK = 2;

    /** What the running platform tells the updater. */
    public static final class Host {
        final Logger logger;
        final File dataFolder;
        final File jarFile;
        final File stagingDir;
        final String version;
        final String platform;
        final String minecraft;
        final String command;
        final boolean applyOwnPending;
        String apiBase;
        Map<String, PublicKey> keys;
        int java = Runtime.version().feature();

        /**
         * @param stagingDir Bukkit's update folder, or the pending-updates directory on Velocity and Sponge.
         * @param platform paper, folia, spigot, velocity or sponge.
         * @param minecraft the server's Minecraft version; null on a proxy.
         * @param applyOwnPending true on Velocity and Sponge, where the bootstrap applies its own update.
         */
        public Host(Logger logger, File dataFolder, File jarFile, File stagingDir, String version, String platform,
                    String minecraft, String command, boolean applyOwnPending) {
            this.logger = logger;
            this.dataFolder = dataFolder;
            this.jarFile = jarFile;
            this.stagingDir = stagingDir;
            this.version = version;
            this.platform = platform;
            this.minecraft = minecraft;
            this.command = command;
            this.applyOwnPending = applyOwnPending;
        }
    }

    public static final class Release {
        public final String version, channel, url, sha256, notes, minecraft;
        public final long size;
        public final int java, percent;
        public final boolean paused;
        public final List<String> servers;

        Release(String version, String channel, String url, String sha256, long size, String notes, int java,
                List<String> servers, String minecraft, int percent, boolean paused) {
            this.version = version;
            this.channel = channel;
            this.url = url;
            this.sha256 = sha256;
            this.size = size;
            this.notes = notes;
            this.java = java;
            this.servers = servers;
            this.minecraft = minecraft;
            this.percent = percent;
            this.paused = paused;
        }
    }

    public static final class Manifest {
        public final List<Release> releases;
        public final Set<String> badVersions;
        public final String minSafeVersion;
        /** When the release tooling last wrote the manifest. */
        public final Instant updated;

        Manifest(List<Release> releases, Set<String> badVersions, String minSafeVersion, Instant updated) {
            this.releases = releases;
            this.badVersions = badVersions;
            this.minSafeVersion = minSafeVersion;
            this.updated = updated;
        }
    }

    public enum Action { NONE, NOTIFY, STAGE }

    public static final class Decision {
        public final Action action;
        /** The release to move to; null when there is none. */
        public final Release target;
        /** The running version is pulled or below the minimum safe version: update even with automatic updates off. */
        public final boolean forced;
        public final String reason;
        /** The owner explicitly asked about a version that failed to start here twice. */
        public final boolean retry;
        /** Set once the target's JAR is staged. */
        public volatile File staged;
        /** Only the check that published the JAR reports a new download. */
        public volatile boolean newlyStaged;

        Decision(Action action, Release target, boolean forced, String reason) {
            this(action, target, forced, reason, false);
        }

        Decision(Action action, Release target, boolean forced, String reason, boolean retry) {
            this.action = action;
            this.retry = retry;
            this.target = target;
            this.forced = forced;
            this.reason = reason;
        }
    }

    private static volatile SelfUpdate installed;

    /** The updater the platform main class started, for {@code /pp upgrade}; null before boot. */
    public static SelfUpdate installed() {
        return installed;
    }

    private final Host host;
    private final File stateDir;
    private volatile Decision last;
    private volatile String lastError;
    private final File defaultPendingFile;
    private BukkitJar bukkitStage;
    private final File stagedRecord;
    private String warnedOwnerState;
    /** Our announced Bukkit stage removed for the owner's JAR, named in the warning while that JAR waits. */
    private String removedForOwner;
    private boolean warnedInvalid;
    // Shutdown must serialize with disk changes without waiting for a manifest or JAR download.
    private final Object publication = new Object();
    private volatile AtomicBoolean stopping = new AtomicBoolean();
    /** Only a release verified by this bootstrap may replace the installed file at shutdown. */
    private volatile Release pending;
    /** A file left by another process has no continuing owner approval. */
    private boolean stagedHere;
    private String runningHash;
    private boolean recoveryAttempted;
    private volatile boolean rolledBack;
    /** The last version a check told operators about without staging it. */
    private volatile String notified;
    private volatile Manifest lastManifest;

    public SelfUpdate(Host host) {
        this.host = host;
        this.stateDir = new File(host.dataFolder, "self-update");
        this.defaultPendingFile = new File(host.stagingDir, host.jarFile.getName());
        this.stagedRecord = new File(stateDir, "staged");
    }

    /** The last check's decision, or null when none finished. */
    public Decision last() {
        return last;
    }

    /** Why the last check or download failed, or null. */
    public String lastError() {
        return lastError;
    }

    public String version() {
        return host.version;
    }

    /**
     * Runs first, before anything else in Plugin Portal: rollback check, update check and staging. Never throws.
     */
    public synchronized Decision boot() {
        installed = this;
        boolean crashedTwice = false;
        try {
            stateDir.mkdirs();
            crashedTwice = unfinishedStarts() >= FAILED_STARTS_BEFORE_ROLLBACK;
            if (crashedTwice) addFailedVersion(host.version);
            if (host.jarFile.isFile()) runningHash = sha256(host.jarFile);
            // A kill can leave the running JAR as its own backup until the next start.
            restoreEarlierBackup();
            // Paper scans even files without a .jar suffix. Older builds downloaded there.
            cleanParts(host.stagingDir, "PluginPortal-");
            cleanParts(stateDir, "(?:PluginPortal|previous)-");
            if (host.applyOwnPending) {
                cleanParts(host.jarFile.getAbsoluteFile().getParentFile(), "PluginPortal-");
                if (!defaultPendingFile.isFile()) Files.deleteIfExists(stagedRecord.toPath());
            } else {
                synchronized (publication) {
                    inspectBukkitStage();
                }
            }
            Decision decision = check(installedChannel(host.version), false);
            if (decision.action == Action.STAGE && alreadyStaged(decision)) {
                if (crashedTwice) return decision; // Recovery applies it immediately and gives its own restart step.
                String when = host.applyOwnPending ? "It applies at the next clean stop." : "It loads on the next restart.";
                log(Level.INFO, "Kept the verified Plugin Portal " + decision.target.version + " update. " + when);
                return decision;
            }
            // A recovery start may never reach command registration.
            if (lastError == null && (!crashedTwice || decision.action == Action.STAGE)) {
                log(decision.action == Action.NONE ? Level.INFO : Level.WARNING, decision.reason);
                if (decision.action == Action.NOTIFY) notified = decision.target.version;
            }
            if (decision.action == Action.STAGE) {
                try {
                    stage(decision);
                } catch (OwnerChange changed) {
                    return last;
                } catch (IOException | RuntimeException alreadyLogged) {
                    // stage() logged why; the decision stands with nothing staged.
                }
            }
            return decision;
        } catch (Throwable t) {
            fail("Could not check for Plugin Portal updates: " + describe(t) + ". Plugin Portal keeps running and checks again on the next start.");
            return null;
        } finally {
            // Give a signed fix priority over the backup, even after a crash. Recover offline too.
            if (crashedTwice) recover(false);
        }
    }

    private void cleanParts(File directory, String prefix) {
        File[] parts = directory.listFiles((dir, name) -> name.matches(prefix + "[0-9]+\\.part"));
        if (parts == null) return;
        for (File part : parts) {
            if (part.isFile() && !part.delete()) log(Level.WARNING, "Could not remove unfinished update " + part + ".");
        }
    }

    private boolean alreadyStaged(Decision decision) {
        Release staged = pending;
        if (staged == null || compareVersions(decision.target.version, staged.version) > 0) return false;
        if (decision.target.version.equals(staged.version)) decision.staged = pendingFile();
        return true;
    }

    /**
     * The periodic check, on a worker thread: the startup check again, for servers that run for days. Stages a
     * release only when it is newer than one this process already staged (the owner's {@code /pp upgrade}
     * included), and names a version it can't stage only once. Returns the decision when it staged or tried to
     * stage a release, or named a new one; null when there is nothing new. Never throws.
     */
    public Decision recheck() {
        return recheck(() -> false);
    }

    public synchronized Decision recheck(BooleanSupplier stopped) {
        if (stopped.getAsBoolean()) return null;
        try {
            Decision previous = last;
            Decision decision = check(installedChannel(host.version), false, stopped);
            if (decision == null || stopped.getAsBoolean()) return null;
            if (decision.action == Action.NONE) {
                notified = null;
                return previous != null && previous.target != null ? decision : null;
            }
            if (decision.action == Action.NOTIFY) {
                if (decision.target.version.equals(notified)) return null;
                log(Level.WARNING, decision.reason);
                notified = decision.target.version;
                return decision;
            }
            if (alreadyStaged(decision)) return null;
            log(Level.WARNING, decision.reason);
            try {
                stage(decision, stopped);
            } catch (OwnerChange changed) {
                return last;
            } catch (IOException | RuntimeException alreadyLogged) {
                // stage() logged why; the next check tries again.
            }
            return stopping.get() || stopped.getAsBoolean() ? null : decision;
        } catch (Throwable t) {
            fail("Could not check for Plugin Portal updates: " + describe(t) + ". Plugin Portal checks again in about 12 hours.");
            return null;
        }
    }

    /** Skip enable only when recovery put a replacement in place. Otherwise count this callback until it completes. */
    public boolean enabling() {
        if (rolledBack) return false;
        synchronized (publication) {
            // Downloads from a previous enable keep their cancelled flag.
            if (stopping.get()) {
                stopping = new AtomicBoolean();
                last = null;
            }
        }
        try {
            stateDir.mkdirs();
            writeMarker(unfinishedStarts() + 1);
        } catch (Throwable t) {
            fail("Could not write the Plugin Portal start marker: " + describe(t));
        }
        return true;
    }

    /** Sponge completed one startup callback. A kill between callbacks is not a plugin failure. */
    public void awaitingEnable() {
        try {
            int before = unfinishedStarts() - 1;
            if (before > 0) writeMarker(before);
            else Files.deleteIfExists(new File(stateDir, "start-marker").toPath());
        } catch (Throwable t) {
            fail("Could not clear the Plugin Portal start marker: " + describe(t));
        }
    }

    /**
     * The rest of Plugin Portal threw while enabling. On the second failed start in a row, stages the JAR
     * that last started right away, so the next start runs it, unless this start already staged a release.
     * Never throws.
     */
    public void failed() {
        recover(true);
    }

    private void recover(boolean enableFailed) {
        try {
            synchronized (publication) {
                if (recoveryAttempted) {
                    if (enableFailed) fail(disabledAdvice());
                    return;
                }
                if (unfinishedStarts() < FAILED_STARTS_BEFORE_ROLLBACK) {
                    if (enableFailed) fail("Restart to try again. After two failed starts Plugin Portal restores the last working version if it has one.");
                    return;
                }
                recoveryAttempted = true;
                rollback(enableFailed);
            }
        } catch (Throwable t) {
            fail("Could not restore the last working Plugin Portal JAR: " + describe(t));
        }
    }

    /** Plugin Portal enabled without an error: clear the start marker and remember this version as healthy. */
    public void started() {
        try {
            synchronized (publication) {
                Files.deleteIfExists(new File(stateDir, "start-marker").toPath());
                Set<String> failed = failedVersions();
                if (failed.remove(host.version)) write(new File(stateDir, "failed-versions"), String.join("\n", failed));
                write(new File(stateDir, "healthy"), host.version);
                if (pending != null) rememberPrevious();
            }
        } catch (Throwable t) {
            fail("Could not clear the Plugin Portal start marker: " + describe(t));
        }
    }

    /** Fetches and verifies the manifest, then decides. {@code manual} is {@code /pp upgrade}. */
    public synchronized Decision check(String channel, boolean manual) throws IOException, GeneralSecurityException {
        return check(channel, manual, () -> false);
    }

    private Decision check(String channel, boolean manual, BooleanSupplier stopped) throws IOException, GeneralSecurityException {
        AtomicBoolean shutdown = stopping;
        if (shutdown.get()) return null;
        Map<String, PublicKey> keys = keys();
        if (keys.isEmpty()) {
            return remember(new Decision(Action.NONE, null, false, "Self-update is off: this build has no release keys."));
        }
        Signed signed = fetchSigned();
        if (!verify(signed.manifest, signed.signatures, keys)) {
            throw new SecurityException("the release manifest is not signed by a key this JAR trusts, so it was ignored");
        }
        Manifest manifest = parseManifest(signed.manifest);
        synchronized (stopped) {
            synchronized (publication) {
                if (shutdown.get() || stopped.getAsBoolean()) return null;
                Set<String> failed = failedVersions();
                acceptNewest(manifest.updated);
                last = null;
                lastManifest = manifest;
                if (ownerChange() != null) return last;
                // Only the private pending folder can contain legacy updates without a record.
                if (host.applyOwnPending || bukkitStage != null) reconcilePending(manifest, failed);
                lastError = null;
                return remember(decide(manifest, host.version, channel, autoUpdate(), manual, installId(), failed,
                        host.platform, host.minecraft, host.java, host.command));
            }
        }
    }

    public boolean isPulled(String version) {
        Manifest manifest = lastManifest;
        return manifest != null && pulled(manifest, version);
    }

    public static final class OwnerChange extends IOException {
        OwnerChange(String reason) { super(reason); }
    }

    private record BukkitJar(File file, String version, String hash) {}

    private File pendingFile() {
        return bukkitStage == null ? defaultPendingFile : bukkitStage.file;
    }

    private String updatePath(File file) {
        return host.stagingDir.getName() + "/" + file.getName();
    }

    /** Identify our file without relying on the network. Only reconcilePending can trust it as a signed fix. */
    private BukkitJar inspectBukkitStage() throws IOException {
        String[] record = stagedRecord.isFile() ? read(stagedRecord).split("\n") : new String[0];
        File[] files = "spigot".equals(host.platform) ? new File[]{defaultPendingFile} : host.stagingDir.listFiles();
        if (files == null) {
            if (!Files.notExists(host.stagingDir.toPath())) throw new IOException("Could not list " + host.stagingDir);
            files = new File[0];
        }
        BukkitJar own = null, owner = null;
        boolean invalid = false;
        for (File file : files) {
            if (!file.isFile()) continue;
            BukkitJar jar;
            try (JarFile candidate = new JarFile(file)) {
                jar = new BukkitJar(file, bukkitVersion(candidate), sha256(file));
            } catch (IOException unreadable) {
                // Unrelated files belong to other plugins unless they occupy our download destination.
                if (file.equals(defaultPendingFile)) invalid = true;
                continue;
            }
            if ((record.length == 2 || record.length == 3) && record[0].equals(jar.version) && record[1].equals(jar.hash)) {
                own = jar;
            } else if (owner == null) {
                owner = jar;
            }
        }
        if (invalid && !warnedInvalid) {
            log(Level.WARNING, updatePath(defaultPendingFile) + " is not a readable Plugin Portal JAR. "
                    + "Delete it before restarting the server. A verified update can replace it.");
        }
        warnedInvalid = invalid;
        bukkitStage = own;
        if (owner == null) removedForOwner = null;
        if (own == null) {
            if (pending != null || stagedRecord.isFile()) forgetPending();
        } else if (owner != null) {
            // Paper applies the first matching descriptor. Never leave our JAR competing with the owner's.
            removedForOwner = own.version;
            removePending();
        } else if (record.length == 3 && !record[2].equals(runningHash)) {
            discard(own.version, "the installed JAR changed before this start");
        }
        return owner;
    }

    /** Called under publication, including after a download. Never replace an owner's change. */
    private OwnerChange ownerChange() throws IOException {
        if (!host.applyOwnPending) {
            BukkitJar owner = inspectBukkitStage();
            if (owner != null) {
                String removed = removedForOwner == null ? ""
                        : ", and removed the " + removedForOwner + " update staged earlier so only that JAR loads";
                return ownerConflict(owner.hash, "Left Plugin Portal " + owner.version + " in " + updatePath(owner.file)
                        + " because Plugin Portal did not stage it" + removed
                        + ". Plugin Portal won't update itself until that JAR loads or you delete it.");
            }
        } else if (!defaultPendingFile.isFile() && (pending != null || stagedRecord.isFile())) {
            forgetPending();
        }
        if (runningHash != null) {
            String installed = host.jarFile.isFile() ? sha256(host.jarFile) : null;
            if (!runningHash.equals(installed)) {
                String reason = "Plugin Portal's JAR changed since this start";
                if (pending != null || bukkitStage != null) {
                    String version = pending != null ? pending.version : bukkitStage.version;
                    reason += ", so the staged " + version + " was removed";
                    removePending();
                }
                String step = installed == null ? "Put a Plugin Portal JAR back before restarting the " + serverType() + "."
                        : "Restart the " + serverType() + " to load the new JAR.";
                return ownerConflict("installed:" + installed, reason + ". " + step);
            }
        }
        warnedOwnerState = null;
        return null;
    }

    private OwnerChange ownerConflict(String hash, String reason) {
        boolean pulled = isPulled(host.version);
        if (pulled) reason += " The running version " + host.version + " was pulled.";
        lastError = reason;
        remember(new Decision(Action.NONE, null, pulled, reason));
        String state = hash + ":" + pulled;
        if (!state.equals(warnedOwnerState)) log(Level.WARNING, reason);
        warnedOwnerState = state;
        return new OwnerChange(reason);
    }

    /** Revalidate an update left by a kill against the signed bytes before it can be applied. */
    private void reconcilePending(Manifest manifest, Set<String> failed) throws IOException {
        if (!pendingFile().isFile()) return;
        if (pending != null && pulled(manifest, pending.version)) {
            discardPull(pending.version);
            return;
        }
        if (stagedHere) return;

        pending = null;
        String hash;
        try {
            hash = sha256(pendingFile());
        } catch (IOException unreadable) {
            log(Level.WARNING, "Could not identify the pending JAR " + pendingFile() + ": " + describe(unreadable));
            return;
        }
        Release staged = null;
        for (Release release : manifest.releases) {
            if (release.sha256.equals(hash) && runsOn(release, host.platform)) {
                staged = release;
                break;
            }
        }
        if (staged == null) {
            String version;
            try {
                version = jarVersion(pendingFile());
            } catch (IOException unidentified) {
                discard(null, describe(unidentified));
                return;
            }
            if (pulled(manifest, version)) discardPull(version);
            else discard(version, "the signed release list does not include this JAR");
            return;
        }
        if (pulled(manifest, staged.version)) {
            discardPull(staged.version);
        } else if (failed.contains(staged.version)) {
            String retry = failed.contains(host.version) ? "" : ". Run /" + host.command + " upgrade --yes to retry it";
            discard(staged.version, "it failed to start twice here" + retry);
        } else if (host.version.equals(staged.version)) {
            discard(staged.version, "it is already running");
        } else {
            String channel = installedChannel(host.version);
            String id = installId();
            boolean auto = autoUpdate();
            Decision automatic = decide(manifest, host.version, channel, auto, false,
                    id, failed, host.platform, host.minecraft, host.java, host.command);
            if (automatic.action != Action.STAGE || !staged.sha256.equals(automatic.target.sha256)) {
                String why;
                if (compareVersions(staged.version, host.version) < 0) {
                    why = "it is older than the running " + host.version;
                } else {
                    why = automatic.action == Action.NOTIFY ? "automatic updates are off"
                            : automatic.target == null ? "it is no longer offered to Plugin Portal " + host.version
                            : "the current update is " + automatic.target.version;
                    Decision manual = decide(manifest, host.version, staged.channel, auto, true,
                            id, failed, host.platform, host.minecraft, host.java, host.command);
                    if (!failed.contains(host.version) && manual.target != null && staged.sha256.equals(manual.target.sha256)) {
                        String flag = staged.channel.equals(channel) ? "" : " --channel " + staged.channel;
                        why += ". Run /" + host.command + " upgrade --yes" + flag + " to stage it again";
                    }
                }
                discard(staged.version, why);
                return;
            }
            try {
                checkJar(pendingFile(), staged, host.platform, host.minecraft, host.java);
                pending = staged;
            } catch (IOException invalid) {
                discard(staged.version, describe(invalid));
            }
        }
    }

    private void discardPull(String version) throws IOException {
        removePending();
        log(Level.WARNING, "Plugin Portal " + version + " was pulled after it was staged, so it was removed. Plugin Portal "
                + host.version + " keeps running.");
    }

    private void removePending() throws IOException {
        try {
            Files.deleteIfExists(pendingFile().toPath());
        } finally {
            forgetPending();
        }
    }

    private void forgetPending() throws IOException {
        bukkitStage = null;
        pending = null;
        stagedHere = false;
        Files.deleteIfExists(stagedRecord.toPath());
        restoreEarlierBackup();
    }

    private void discard(String version, String reason) throws IOException {
        String name = version == null ? pendingFile().getName() : "Plugin Portal " + version;
        removePending();
        log(Level.WARNING, "Removed " + name + " from pending updates because " + reason + ".");
    }

    public static final class Superseded extends IOException {
        public final String command;

        Superseded(String command) {
            super("Another check ran. This offer is out of date.");
            this.command = "/" + command + " upgrade";
        }
    }

    /** Stop outstanding checks and downloads from changing any files after shutdown. */
    public void stop() {
        synchronized (publication) {
            stopping.set(true);
        }
    }

    /** Downloads, checks and stages the decision's target. Throws with a reason when it can't. */
    public synchronized File stage(Decision decision) throws IOException {
        return stage(decision, () -> false);
    }

    private File stage(Decision decision, BooleanSupplier stopped) throws IOException {
        Release release = decision.target;
        AtomicBoolean shutdown = stopping;
        synchronized (publication) {
            if (shutdown.get() || stopped.getAsBoolean()) return null;
            if (decision != last) throw new Superseded(host.command);
            if (pending != null && pending.sha256.equals(release.sha256)) {
                stagedHere = true;
                log(Level.INFO, "Plugin Portal " + release.version + " is already staged. It loads on the next restart.");
                decision.staged = pendingFile();
                return pendingFile();
            }
        }
        try {
            host.stagingDir.mkdirs();
            File part = File.createTempFile("PluginPortal-", ".part", stateDir);
            try {
                download(release, part);
                checkJar(part, release, host.platform, host.minecraft, host.java);
                // The timer stops under this same lock. Never hold it across a network read.
                synchronized (stopped) {
                    synchronized (publication) {
                        if (shutdown.get() || stopped.getAsBoolean()) return null;
                        OwnerChange conflict = ownerChange();
                        if (conflict != null) throw conflict;
                        publish(part, release.version, release.sha256);
                        pending = release;
                        stagedHere = true;
                        try {
                            rememberPrevious();
                        } catch (IOException e) {
                            fail("Could not save the rollback copy of Plugin Portal " + host.version + ": " + describe(e));
                        }
                    }
                }
            } finally {
                Files.deleteIfExists(part.toPath());
            }
        } catch (OwnerChange changed) {
            throw changed;
        } catch (IOException | RuntimeException e) {
            fail("Could not download Plugin Portal " + release.version + ": " + describe(e) + ". Nothing was changed.");
            throw e;
        }
        log(Level.WARNING, "Staged Plugin Portal " + release.version + " (signature and SHA-256 checked). It loads on the next restart.");
        decision.newlyStaged = true;
        decision.staged = pendingFile();
        return pendingFile();
    }

    /** Record ownership before the rename so a reload can still withdraw a published JAR. */
    private void publish(File part, String version, String hash) throws IOException {
        String previous = stagedRecord.isFile() ? read(stagedRecord) : null;
        // Bind a Bukkit stage to the installed bytes even if the owner swaps JARs before a plugin reload.
        String source = !host.applyOwnPending && runningHash != null ? "\n" + runningHash : "";
        write(stagedRecord, version + "\n" + hash + source);
        try {
            move(part, pendingFile());
        } catch (IOException failure) {
            if (previous == null) Files.deleteIfExists(stagedRecord.toPath());
            else write(stagedRecord, previous);
            throw failure;
        }
    }

    /** Bukkit applies its own update folder on restart. Velocity and Sponge need the move here. */
    public void applyOwnPending() {
        synchronized (publication) {
            if (pending == null && bukkitStage == null) return;
            try {
                if (ownerChange() != null || pending == null) return;
                if (runningHash == null) discard(pending.version, "the installed JAR could not be verified at startup");
                else if (host.applyOwnPending) {
                    installPending();
                    log(Level.WARNING, "Applied the staged Plugin Portal JAR. Restart the " + serverType() + " to load it.");
                }
            } catch (IOException e) {
                fail("Could not apply the staged Plugin Portal JAR: " + describe(e));
            }
        }
    }

    private void installPending() throws IOException {
        replaceJar(pendingFile(), pending.sha256);
        pending = null;
        stagedHere = false;
        if (!pendingFile().delete()) log(Level.WARNING, "Could not remove the applied update " + pendingFile() + ".");
        if (stagedRecord.exists() && !stagedRecord.delete()) log(Level.WARNING, "Could not remove " + stagedRecord + ".");
    }

    public String serverType() {
        return "velocity".equals(host.platform) ? "proxy" : "server";
    }

    /** Rename on the destination filesystem. Paper scans every file in its update folder, even .part files. */
    private void replaceJar(File source, String expectedHash) throws IOException {
        File target = host.applyOwnPending ? host.jarFile : pendingFile();
        File directory = host.applyOwnPending ? target.getAbsoluteFile().getParentFile() : stateDir;
        if (!host.applyOwnPending) host.stagingDir.mkdirs();
        File part = File.createTempFile("PluginPortal-", ".part", directory);
        try {
            Files.copy(source.toPath(), part.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (expectedHash != null && !expectedHash.equals(sha256(part))) throw new IOException("SHA-256 mismatch");
            try {
                if (host.applyOwnPending) move(part, target);
                else publish(part, jarVersion(part), sha256(part));
            } catch (IOException e) {
                String reason = e instanceof FileSystemException ? ((FileSystemException) e).getReason() : e.getMessage();
                if (reason == null) reason = e.getClass().getSimpleName();
                throw new IOException(reason + ". Stop the " + serverType() + ". Copy " + source.getAbsolutePath()
                        + " over " + host.jarFile.getAbsolutePath() + ". Start the " + serverType() + " again.", e);
            }
        } finally {
            Files.deleteIfExists(part.toPath());
        }
    }

    // Decision

    /** The manifest pulls this version: listed as bad, or below the minimum safe version. */
    static boolean pulled(Manifest m, String version) {
        return m.badVersions.contains(version) || (m.minSafeVersion != null && compareVersions(version, m.minSafeVersion) < 0);
    }

    static Decision decide(Manifest m, String current, String channel, boolean auto, boolean manual, String installId,
                           Set<String> failed, String platform, String minecraft, int java, String command) {
        boolean bad = m.badVersions.contains(current);
        boolean belowMin = m.minSafeVersion != null && compareVersions(current, m.minSafeVersion) < 0;
        boolean forced = bad || belowMin;
        Release best = null;
        // A forced move prefers what this install is in the rollout for, and falls back to any good release.
        Release bestOutsideRollout = null;
        String unmetReason = null;
        Release failedHere = null;
        for (Release r : m.releases) {
            if (r.version.equals(current) || pulled(m, r.version) || r.paused) continue;
            if (!"stable".equals(r.channel) && !"beta".equals(channel)) continue;
            boolean newer = compareVersions(r.version, current) > 0;
            // The owner asking for an update skips the gradual rollout, but never a release still at 0%.
            // A notification follows the rollout like an automatic install, so it never reaches every server at once.
            boolean offered = manual ? r.percent > 0 : bucket(installId, r.version) < r.percent;
            if (forced) {
                if (!bad && !newer) continue;
            } else {
                if (!newer || !offered) continue;
            }
            String unmet = unmet(r, platform, minecraft, java);
            if (unmet != null) {
                unmetReason = r.version + " " + unmet;
                continue;
            }
            // A version that failed to start here twice is only installed again when the owner asks for it.
            if (failed.contains(r.version)) {
                if (failedHere == null || compareVersions(r.version, failedHere.version) > 0) failedHere = r;
                continue;
            }
            if (forced && !offered) {
                if (bestOutsideRollout == null || compareVersions(r.version, bestOutsideRollout.version) > 0) bestOutsideRollout = r;
                continue;
            }
            if (best == null || compareVersions(r.version, best.version) > 0) best = r;
        }
        if (best == null) best = bestOutsideRollout;
        if (best == null && manual) best = failedHere;
        String why = bad ? "Plugin Portal " + current + " was pulled"
                : belowMin ? "Plugin Portal " + current + " is below the minimum safe version " + m.minSafeVersion : null;
        if (best == null) {
            String skipped = failedHere != null ? " (" + failedHere.version + " failed to start here twice; run /" + command + " upgrade --yes to try it again)"
                    : unmetReason == null ? "" : " (" + unmetReason + ")";
            if (forced) return new Decision(Action.NONE, null, true, why + ", but no safe release fits this server" + skipped + ".");
            return new Decision(Action.NONE, null, false, "Plugin Portal " + current + " is up to date on the " + channel + " channel" + skipped + ".");
        }
        if (forced) return new Decision(Action.STAGE, best, true, why + ": updating to " + best.version + ", even if automatic updates are off.", failed.contains(best.version));
        if (auto || manual) return new Decision(Action.STAGE, best, false, "Plugin Portal " + best.version + " is available: updating.", failed.contains(best.version));
        return new Decision(Action.NOTIFY, best, false, "Plugin Portal " + best.version + " is available. Run /" + command + " upgrade --yes to download it.");
    }

    /** Why a release can't run here, or null when it can. */
    static String unmet(Release r, String platform, String minecraft, int java) {
        if (r.java > java) return "needs Java " + r.java;
        if (!runsOn(r, platform)) return "doesn't run on " + platform;
        if (minecraft != null && !r.minecraft.isEmpty() && !"*".equals(r.minecraft)) {
            if (!r.minecraft.startsWith(">=")) return "has a Minecraft range this version can't read";
            if (compareVersions(minecraft, r.minecraft.substring(2)) < 0) return "needs Minecraft " + r.minecraft;
        }
        return null;
    }

    /**
     * Sponge has its own JAR, listed as a separate release of the same version. A Sponge server takes only a
     * release that names sponge; every other server never takes one that does. An empty list (older manifests)
     * means the main JAR.
     */
    static boolean runsOn(Release r, String platform) {
        boolean sponge = r.servers.contains("sponge");
        if ("sponge".equals(platform)) return sponge;
        if (sponge) return false;
        return r.servers.isEmpty() || r.servers.contains(platform) || ("paper".equals(platform) && r.servers.contains("spigot"));
    }

    /** A stable 0-99 bucket per install and release, so a rollout reaches different servers first each time. */
    static int bucket(String installId, String version) {
        byte[] hash = digest((installId + "/" + version).getBytes(StandardCharsets.UTF_8));
        long value = ((hash[0] & 0xFFL) << 24) | ((hash[1] & 0xFFL) << 16) | ((hash[2] & 0xFFL) << 8) | (hash[3] & 0xFFL);
        return (int) (value % 100);
    }

    static String installedChannel(String version) {
        return version.contains("-") ? "beta" : "stable";
    }

    /** Compares Plugin Portal versions: numbers part by part, a release above its prereleases, build metadata ignored. */
    public static int compareVersions(String left, String right) {
        String l = left.split("\\+", 2)[0];
        String r = right.split("\\+", 2)[0];
        long[] lp = numbers(l.split("-", 2)[0]);
        long[] rp = numbers(r.split("-", 2)[0]);
        for (int i = 0; i < Math.max(lp.length, rp.length); i++) {
            int diff = Long.compare(i < lp.length ? lp[i] : 0, i < rp.length ? rp[i] : 0);
            if (diff != 0) return diff;
        }
        List<String> lpre = parts(l.contains("-") ? l.substring(l.indexOf('-') + 1) : "");
        List<String> rpre = parts(r.contains("-") ? r.substring(r.indexOf('-') + 1) : "");
        if (lpre.isEmpty()) return rpre.isEmpty() ? 0 : 1;
        if (rpre.isEmpty()) return -1;
        for (int i = 0; i < Math.min(lpre.size(), rpre.size()); i++) {
            Long a = number(lpre.get(i));
            Long b = number(rpre.get(i));
            int diff = a != null && b != null ? Long.compare(a, b) : a != null ? -1 : b != null ? 1 : lpre.get(i).compareTo(rpre.get(i));
            if (diff != 0) return diff;
        }
        return Integer.compare(lpre.size(), rpre.size());
    }

    private static long[] numbers(String base) {
        List<Long> out = new ArrayList<>();
        for (String part : base.split("[^0-9]+")) {
            if (part.isEmpty()) continue;
            Long n = number(part);
            out.add(n == null ? 0L : n);
        }
        long[] result = new long[out.size()];
        for (int i = 0; i < result.length; i++) result[i] = out.get(i);
        return result;
    }

    private static List<String> parts(String pre) {
        List<String> out = new ArrayList<>();
        for (String part : pre.split("\\.")) if (!part.isEmpty()) out.add(part);
        return out;
    }

    private static Long number(String s) {
        if (s.isEmpty() || s.length() > 18) return null;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return null;
        return Long.parseLong(s);
    }

    // Signature and manifest

    static boolean verify(String manifest, List<String[]> signatures, Map<String, PublicKey> keys) {
        byte[] bytes = manifest.getBytes(StandardCharsets.UTF_8);
        for (String[] s : signatures) {
            PublicKey key = keys.get(s[0]);
            if (key == null) continue;
            try {
                Signature verifier = Signature.getInstance("Ed25519");
                verifier.initVerify(key);
                verifier.update(bytes);
                if (verifier.verify(Base64.getDecoder().decode(s[1]))) return true;
            } catch (GeneralSecurityException | IllegalArgumentException ignored) {
                // A malformed signature counts as no signature.
            }
        }
        return false;
    }

    public static PublicKey publicKey(String base64Spki) throws GeneralSecurityException {
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(base64Spki)));
    }

    static List<String[]> parseSignatures(Object value) {
        List<String[]> out = new ArrayList<>();
        for (Object item : list(value, "signatures")) {
            Map<String, Object> s = object(item, "signature");
            out.add(new String[]{string(s, "keyId"), string(s, "signature")});
        }
        return out;
    }

    /** Strict: the manifest is written by renderManifest, so anything unexpected is refused, not guessed at. */
    static Manifest parseManifest(String text) {
        Map<String, Object> m = object(Json.parse(text), "manifest");
        if (integer(m, "schema") != 1) throw new IllegalArgumentException("manifest schema must be 1");
        List<Release> releases = new ArrayList<>();
        for (Object item : list(m.get("releases"), "releases")) {
            Map<String, Object> r = object(item, "release");
            String version = string(r, "version");
            if (!VERSION.matcher(version).matches()) throw new IllegalArgumentException("bad release version");
            String channel = string(r, "channel");
            if (!channel.equals("stable") && !channel.equals("beta")) throw new IllegalArgumentException(version + ": bad channel");
            String sha = string(r, "sha256");
            if (!SHA256.matcher(sha).matches()) throw new IllegalArgumentException(version + ": bad sha256");
            long size = integer(r, "size");
            if (size <= 0 || size > MAX_JAR_BYTES) throw new IllegalArgumentException(version + ": bad size");
            Map<String, Object> requires = object(r.get("requires"), "requires");
            Map<String, Object> rollout = object(r.get("rollout"), "rollout");
            long percent = integer(rollout, "percent");
            if (percent < 0 || percent > 100) throw new IllegalArgumentException(version + ": bad rollout percent");
            List<String> servers = new ArrayList<>();
            for (Object s : list(requires.get("servers"), "servers")) {
                if (!(s instanceof String)) throw new IllegalArgumentException(version + ": bad servers");
                servers.add((String) s);
            }
            Object paused = rollout.get("paused");
            if (!(paused instanceof Boolean)) throw new IllegalArgumentException(version + ": bad rollout pause");
            releases.add(new Release(version, channel, string(r, "url"), sha, size, string(r, "notes"),
                    (int) integer(requires, "java"), Collections.unmodifiableList(servers), string(requires, "mc"),
                    (int) percent, (Boolean) paused));
        }
        Set<String> bad = new HashSet<>();
        for (Object v : list(m.get("badVersions"), "badVersions")) {
            if (!(v instanceof String)) throw new IllegalArgumentException("bad badVersions");
            bad.add((String) v);
        }
        Object min = m.get("minSafeVersion");
        if (min != null && !(min instanceof String)) throw new IllegalArgumentException("bad minSafeVersion");
        if (!m.containsKey("minSafeVersion")) throw new IllegalArgumentException("missing minSafeVersion");
        Instant updated = instant(string(m, "updated"));
        if (updated == null) throw new IllegalArgumentException("bad updated time");
        return new Manifest(Collections.unmodifiableList(releases), Collections.unmodifiableSet(bad), (String) min, updated);
    }

    /** An ISO-8601 UTC time such as 2026-12-08T20:22:17.058Z, or null when it isn't one. */
    private static Instant instant(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Object value, String what) {
        if (!(value instanceof Map)) throw new IllegalArgumentException(what + " must be an object");
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Object value, String what) {
        if (!(value instanceof List)) throw new IllegalArgumentException(what + " must be an array");
        return (List<Object>) value;
    }

    private static String string(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (!(v instanceof String)) throw new IllegalArgumentException(key + " must be a string");
        return (String) v;
    }

    private static long integer(Map<String, Object> o, String key) {
        Object v = o.get(key);
        if (!(v instanceof Long)) throw new IllegalArgumentException(key + " must be a whole number");
        return (Long) v;
    }

    // Network

    String apiBase() {
        if (host.apiBase != null) return host.apiBase;
        return dev() ? System.getProperty("pluginportal.apiUrl", DEV_API) : PRODUCTION_API;
    }

    private static boolean dev() {
        return Boolean.getBoolean("pluginportal.dev");
    }

    Map<String, PublicKey> keys() throws GeneralSecurityException {
        if (host.keys != null) return host.keys;
        Map<String, PublicKey> keys = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : RELEASE_KEYS.entrySet()) keys.put(e.getKey(), publicKey(e.getValue()));
        if (dev()) {
            for (Map.Entry<String, String> e : DEV_KEYS.entrySet()) keys.put(e.getKey(), publicKey(e.getValue()));
            String local = System.getProperty("pluginportal.devKey");
            if (local != null) keys.put("dev-local", publicKey(local));
        }
        return keys;
    }

    /** The manifest's exact text and its signatures, as {@code /v4/self} serves them. */
    static final class Signed {
        final String manifest;
        final List<String[]> signatures;

        Signed(String manifest, List<String[]> signatures) {
            this.manifest = manifest;
            this.signatures = signatures;
        }
    }

    private Signed fetchSigned() throws IOException {
        HttpURLConnection c = open(apiBase().replaceAll("/+$", "") + "/v4/self");
        try {
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("GET /v4/self answered HTTP " + status);
            byte[] body = readCapped(c.getInputStream(), MAX_MANIFEST_BYTES);
            Map<String, Object> o = object(Json.parse(new String(body, StandardCharsets.UTF_8)), "response");
            return new Signed(string(o, "manifest"), parseSignatures(o.get("signatures")));
        } finally {
            c.disconnect();
        }
    }

    private void download(Release release, File part) throws IOException {
        HttpURLConnection c = open(release.url);
        try {
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("the download answered HTTP " + status);
            long length = c.getContentLengthLong();
            if (length >= 0 && length != release.size) throw new IOException("the server announced " + length + " bytes, the manifest says " + release.size);
            MessageDigest digest = sha256Digest();
            long total = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = Files.newOutputStream(part.toPath())) {
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    total += n;
                    if (total > release.size) throw new IOException("the download is larger than the manifest's " + release.size + " bytes");
                    digest.update(buffer, 0, n);
                    out.write(buffer, 0, n);
                }
            }
            if (total != release.size) throw new IOException("the download stopped at " + total + " of " + release.size + " bytes");
            String hash = hex(digest.digest());
            if (!hash.equals(release.sha256)) throw new IOException("SHA-256 mismatch: got " + hash + ", the signed manifest says " + release.sha256);
        } finally {
            c.disconnect();
        }
    }

    private HttpURLConnection open(String url) throws IOException {
        URI uri = URI.create(url);
        String scheme = uri.getScheme();
        if (!"https".equals(scheme) && !(dev() && "http".equals(scheme))) throw new IOException("refusing a non-HTTPS URL");
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        c.setConnectTimeout(CONNECT_TIMEOUT_MS);
        c.setReadTimeout(READ_TIMEOUT_MS);
        // HttpURLConnection never follows an HTTPS to HTTP redirect.
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "PluginPortal-Bootstrap/" + host.version + " (" + host.platform + ")");
        c.setRequestProperty("Accept", "application/json, application/java-archive");
        return c;
    }

    private static byte[] readCapped(InputStream in, int max) throws IOException {
        try (InputStream input = in) {
            byte[] bytes = input.readNBytes(max + 1);
            if (bytes.length > max) throw new IOException("the response is larger than " + max + " bytes");
            return bytes;
        }
    }

    /**
     * The download must be the JAR this server runs (the Sponge JAR on Sponge, the main JAR everywhere else),
     * and must load here. A JAR the server refuses before Plugin Portal's main class runs can't count a failed
     * start, roll back or update again, so this checks what the server reads first: this platform's descriptor
     * (name, main class, version and loader fields) and the Java version the main class and the bootstrap need.
     */
    static void checkJar(File file, Release release, String platform, String minecraft, int java) throws IOException {
        try (JarFile jar = new JarFile(file)) {
            if (jar.getEntry("paper-plugin.yml") != null) throw new IOException("it has an unexpected paper-plugin.yml");
            boolean sponge = jar.getEntry("META-INF/sponge_plugins.json") != null;
            boolean main = jar.getEntry("plugin.yml") != null && jar.getEntry("velocity-plugin.json") != null;
            if ("sponge".equals(platform) ? !sponge || main : !main || sponge) {
                throw new IOException("the download is not the Plugin Portal JAR for " + platform);
            }
            String mainClass;
            if ("sponge".equals(platform)) {
                Map<String, Object> plugin = spongePlugin(jar);
                expect("sponge_plugins.json", "entrypoint", plugin.get("entrypoint"), SPONGE_MAIN);
                expect("sponge_plugins.json", "version", plugin.get("version"), release.version);
                mainClass = SPONGE_MAIN;
            } else if ("velocity".equals(platform)) {
                Map<String, Object> descriptor = jsonEntry(jar, "velocity-plugin.json");
                expect("velocity-plugin.json", "id", descriptor.get("id"), "pluginportal");
                expect("velocity-plugin.json", "main", descriptor.get("main"), VELOCITY_MAIN);
                expect("velocity-plugin.json", "version", descriptor.get("version"), release.version);
                mainClass = VELOCITY_MAIN;
            } else {
                String yml = new String(entryBytes(jar, "plugin.yml"), StandardCharsets.UTF_8);
                expect("plugin.yml", "name", yamlValue(yml, null, "name"), "PluginPortal");
                expect("plugin.yml", "main", yamlValue(yml, null, "main"), BUKKIT_MAIN);
                expect("plugin.yml", "version", yamlValue(yml, null, "version"), release.version);
                String api = yamlValue(yml, null, "api-version");
                if (api != null && minecraft != null && compareVersions(api, minecraft) > 0) {
                    throw new IOException("its plugin.yml needs api-version " + api + " and this server runs Minecraft " + minecraft + ", so the server would refuse it");
                }
                if ("folia".equals(platform) && !"true".equalsIgnoreCase(yamlValue(yml, null, "folia-supported"))) {
                    throw new IOException("its plugin.yml doesn't say folia-supported: true, so Folia would refuse it");
                }
                mainClass = BUKKIT_MAIN;
            }
            int needs = javaNeeded(jar, mainClass);
            if (needs > java) throw new IOException("it needs Java " + needs + " and this server runs Java " + java + ", so the server would refuse it");
        }
    }

    private static Map<String, Object> spongePlugin(JarFile jar) throws IOException {
        try {
            for (Object plugin : list(jsonEntry(jar, "META-INF/sponge_plugins.json").get("plugins"), "sponge_plugins.json plugins")) {
                if (plugin instanceof Map && "pluginportal".equals(((Map<?, ?>) plugin).get("id"))) return object(plugin, "plugin");
            }
            throw new IOException("its sponge_plugins.json has no pluginportal plugin");
        } catch (IllegalArgumentException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /** An owner's build can have a version label outside the signed release format. */
    private String bukkitVersion(JarFile jar) throws IOException {
        String descriptor = !"spigot".equals(host.platform) && jar.getEntry("paper-plugin.yml") != null
                ? "paper-plugin.yml" : "plugin.yml";
        String yml = new String(entryBytes(jar, descriptor), StandardCharsets.UTF_8);
        expect(descriptor, "name", yamlValue(yml, null, "name"), "PluginPortal");
        String version = yamlValue(yml, null, "version");
        if (version == null || version.isBlank()) throw new IOException("missing Plugin Portal version in " + descriptor);
        return version;
    }

    /** A crash can leave previous.version one write behind previous.jar. Trust the loader's descriptor. */
    private String jarVersion(File file) throws IOException {
        try (JarFile jar = new JarFile(file)) {
            Object version;
            if ("sponge".equals(host.platform)) {
                version = spongePlugin(jar).get("version");
            } else if ("velocity".equals(host.platform)) {
                Map<String, Object> descriptor = jsonEntry(jar, "velocity-plugin.json");
                expect("velocity-plugin.json", "id", descriptor.get("id"), "pluginportal");
                version = descriptor.get("version");
            } else {
                version = bukkitVersion(jar);
            }
            if (!(version instanceof String) || !VERSION.matcher((String) version).matches()) {
                throw new IOException("missing or invalid Plugin Portal version in " + file);
            }
            return (String) version;
        }
    }

    private static void expect(String descriptor, String field, Object actual, String wanted) throws IOException {
        if (!wanted.equals(actual)) {
            throw new IOException("its " + descriptor + " " + field + " is " + (actual == null ? "missing" : actual) + ", not " + wanted);
        }
    }

    private static Map<String, Object> jsonEntry(JarFile jar, String name) throws IOException {
        try {
            return object(Json.parse(new String(entryBytes(jar, name), StandardCharsets.UTF_8)), name);
        } catch (IllegalArgumentException e) {
            throw new IOException("its " + name + " can't be read: " + e.getMessage());
        }
    }

    private static byte[] entryBytes(JarFile jar, String name) throws IOException {
        java.util.zip.ZipEntry entry = jar.getEntry(name);
        if (entry == null) throw new IOException("it has no " + name);
        try (InputStream in = jar.getInputStream(entry)) {
            return in.readAllBytes();
        }
    }

    /** The Java version the main class and every bootstrap class need, from their class-file versions. */
    private static int javaNeeded(JarFile jar, String mainClass) throws IOException {
        String mainEntry = mainClass.replace('.', '/') + ".class";
        if (jar.getEntry(mainEntry) == null) throw new IOException("it has no main class " + mainClass);
        for (String name : List.of(BOOTSTRAP_CLASSES + "SelfUpdate.class", BOOTSTRAP_CLASSES + "PortalEntry.class")) {
            if (jar.getEntry(name) == null) throw new IOException("it has no " + name);
        }
        if (SPONGE_MAIN.equals(mainClass) && jar.getEntry("gg/flyte/pluginportal/sponge/SpongeEntry.class") == null) {
            throw new IOException("it has no SpongeEntry.class");
        }
        int needs = 0;
        for (java.util.Enumeration<java.util.jar.JarEntry> e = jar.entries(); e.hasMoreElements(); ) {
            String name = e.nextElement().getName();
            if (!name.equals(mainEntry) && !(name.startsWith(BOOTSTRAP_CLASSES) && name.endsWith(".class"))) continue;
            byte[] head;
            try (InputStream in = jar.getInputStream(jar.getEntry(name))) {
                head = in.readNBytes(8);
            }
            if (head.length < 8 || (head[0] & 0xFF) != 0xCA || (head[1] & 0xFF) != 0xFE || (head[2] & 0xFF) != 0xBA || (head[3] & 0xFF) != 0xBE) {
                throw new IOException(name + " is not a class file");
            }
            needs = Math.max(needs, (((head[6] & 0xFF) << 8) | (head[7] & 0xFF)) - 44);
        }
        return needs;
    }

    // Local state: start marker, rollback, healthy version, previous JAR

    /** Starts of this version in a row that never reached {@link #started}, including one enabling now. */
    private int unfinishedStarts() throws IOException {
        File marker = new File(stateDir, "start-marker");
        if (!marker.isFile()) return 0;
        String[] lines = read(marker).split("\n");
        if (lines.length < 2) return 0;
        try {
            int starts = Integer.parseInt(lines[1].trim());
            if (lines[0].equals(host.version)) return starts;
            if (starts >= FAILED_STARTS_BEFORE_ROLLBACK) addFailedVersion(lines[0]);
            Files.deleteIfExists(marker.toPath());
            return 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private void writeMarker(int starts) throws IOException {
        write(new File(stateDir, "start-marker"), host.version + "\n" + starts);
    }

    private String manualRecovery() {
        String folder = "sponge".equals(host.platform) ? "mods/" : "plugins/";
        return "If it still fails, stop the " + serverType() + ". Replace the Plugin Portal JAR in " + folder
                + " with another release by hand. Start the " + serverType() + " again.";
    }

    private String disabledAdvice() {
        return "Plugin Portal is off for this start. Fix the startup error and restart the " + serverType() + ".";
    }

    /** A verified fix beats the backup. Only a successful placement closes the enable gate. */
    private void rollback(boolean enableFailed) throws IOException {
        addFailedVersion(host.version);
        restoreEarlierBackup();
        if (ownerChange() != null) return;
        String failure = null;
        if (pending != null) {
            String version = pending.version;
            try {
                if (host.applyOwnPending) installPending();
                rolledBack = true;
                log(Level.SEVERE, "Plugin Portal " + host.version + " failed to start twice in a row. Restart the "
                        + serverType() + " to load Plugin Portal " + version + ".");
                return;
            } catch (IOException e) {
                // Keep the source for a manual copy, but don't try the same move again at shutdown.
                failure = "Could not apply the staged Plugin Portal JAR: " + describe(e);
                forgetPending();
            }
        }
        File previous = new File(stateDir, "previous.jar");
        if (previous.isFile()) {
            String version = jarVersion(previous);
            if (!failedVersions().contains(version)) {
                replaceJar(previous, null);
                rolledBack = true;
                log(Level.SEVERE, "Plugin Portal " + host.version + " failed to start twice in a row. Restored " + version
                        + ". Restart the " + serverType() + " to load it.");
                return;
            }
        }
        if (failure != null) {
            fail(failure);
            return;
        }
        String advice = (enableFailed ? disabledAdvice() : "Trying this version again.") + " " + manualRecovery();
        log(Level.WARNING, "Plugin Portal " + host.version + " did not finish starting twice. There is no other version to go back to. " + advice);
    }

    /** Preserve the last healthy bytes, or the owner's original install until one starts cleanly. */
    private void rememberPrevious() throws IOException {
        if (runningHash == null || rolledBack || failedVersions().contains(host.version)) return;
        File healthy = new File(stateDir, "healthy");
        boolean startedHere = healthy.isFile() && read(healthy).trim().equals(host.version);
        File previous = new File(stateDir, "previous.jar");
        File version = new File(stateDir, "previous.version");
        if (previous.isFile() && (!startedHere || runningHash.equals(sha256(previous)))) return;
        stateDir.mkdirs();
        File part = File.createTempFile("previous-", ".part", stateDir);
        try {
            Files.copy(host.jarFile.toPath(), part.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (!runningHash.equals(sha256(part))) return;
            // Keep a distinct rollback option until the replacement actually runs.
            if (previous.isFile()) Files.copy(previous.toPath(), new File(stateDir, "earlier.jar").toPath(), StandardCopyOption.REPLACE_EXISTING);
            move(part, previous);
            write(version, host.version);
        } finally {
            Files.deleteIfExists(part.toPath());
        }
    }

    private void restoreEarlierBackup() throws IOException {
        File earlier = new File(stateDir, "earlier.jar");
        if (!earlier.isFile() || runningHash == null) return;
        File previous = new File(stateDir, "previous.jar");
        if (previous.isFile() && runningHash.equals(sha256(previous))) {
            String version = jarVersion(earlier);
            move(earlier, previous);
            write(new File(stateDir, "previous.version"), version);
        } else {
            Files.delete(earlier.toPath());
        }
    }

    /**
     * Refuses a signed manifest older than the newest this install accepted, so an old one can't be served
     * again to undo a pull. Compares with the stored time only, never the clock; the same time is fine.
     */
    private void acceptNewest(Instant updated) throws IOException {
        File file = new File(stateDir, dev() ? "manifest-updated-dev" : "manifest-updated");
        Instant accepted = file.isFile() ? instant(read(file).trim()) : null;
        if (accepted != null && updated.isBefore(accepted)) {
            throw new SecurityException("the release manifest (updated " + updated + ") is older than one this server already accepted ("
                    + accepted + "), so it was ignored");
        }
        if (accepted == null || updated.isAfter(accepted)) write(file, updated.toString());
    }

    Set<String> failedVersions() throws IOException {
        File file = new File(stateDir, "failed-versions");
        Set<String> out = new HashSet<>();
        if (!file.isFile()) return out;
        for (String line : read(file).split("\n")) if (!line.trim().isEmpty()) out.add(line.trim());
        return out;
    }

    private void addFailedVersion(String version) throws IOException {
        Set<String> failed = failedVersions();
        if (failed.add(version)) write(new File(stateDir, "failed-versions"), String.join("\n", failed));
    }

    /** {@code EnabledFeatures.AUTOMATICALLY_UPDATE_PPP} defaults to on only when absent. */
    boolean autoUpdate() throws IOException {
        String value = configValue("EnabledFeatures", "AUTOMATICALLY_UPDATE_PPP");
        if (value == null) return true;
        return value.equalsIgnoreCase("true") || value.equalsIgnoreCase("yes") || value.equalsIgnoreCase("on");
    }

    /**
     * This install's rollout ID, made once and kept in {@code self-update/install-id}: the install's
     * {@code PluginPortalUpdates.ServerId} when it has one, so existing installs keep their buckets, or a
     * random one, so fresh containers with identical paths still spread across buckets.
     */
    String installId() throws IOException {
        File file = new File(stateDir, "install-id");
        String id = file.isFile() ? read(file).trim() : "";
        if (!id.isEmpty()) return id;
        id = configValue("PluginPortalUpdates", "ServerId");
        if (id == null || id.isEmpty()) id = UUID.randomUUID().toString();
        write(file, id);
        return id;
    }

    /** Reads one {@code section: key: value} from config.yml without a YAML library. */
    private String configValue(String section, String key) throws IOException {
        File config = new File(host.dataFolder, "config.yml");
        return config.isFile() ? yamlValue(read(config), section, key) : null;
    }

    /**
     * One scalar from a YAML block or inline map, without a YAML library: a top-level {@code key}, or {@code key} one level
     * under the top-level {@code section}. Handles what hand edits add: comments, quoted keys and values, a space
     * before the colon, a byte order mark. Null when the key isn't there.
     */
    static String yamlValue(String text, String section, String key) {
        boolean inSection = false;
        for (String line : text.replace("﻿", "").replace("\r", "").split("\n")) {
            String[] entry = yamlEntry(line);
            if (entry == null) continue;
            boolean topLevel = !Character.isWhitespace(line.charAt(0));
            if (section == null) {
                if (topLevel && entry[0].equals(key)) return entry[1];
            } else if (topLevel) {
                inSection = entry[0].equals(section);
                if (inSection && entry[1].startsWith("{")) {
                    for (String field : entry[1].substring(1).split("[,}]")) {
                        String[] item = yamlEntry(field);
                        if (item != null && item[0].equals(key)) return item[1];
                    }
                }
            } else if (inSection && entry[0].equals(key)) {
                return entry[1];
            }
        }
        return null;
    }

    /** {key, value} from one {@code key: value} line, quotes and comment removed; null for anything else. */
    private static String[] yamlEntry(String line) {
        String rest = line.trim();
        if (rest.isEmpty() || rest.startsWith("#")) return null;
        String key;
        if (rest.startsWith("\"") || rest.startsWith("'")) {
            int end = rest.indexOf(rest.charAt(0), 1);
            if (end < 0) return null;
            key = rest.substring(1, end);
            rest = rest.substring(end + 1).trim();
            if (!rest.startsWith(":")) return null;
            rest = rest.substring(1);
        } else {
            int colon = rest.indexOf(':');
            while (colon >= 0 && colon + 1 < rest.length() && !Character.isWhitespace(rest.charAt(colon + 1))) colon = rest.indexOf(':', colon + 1);
            if (colon < 0) return null;
            key = rest.substring(0, colon).trim();
            rest = rest.substring(colon + 1);
        }
        String value = rest.trim();
        if (value.startsWith("\"") || value.startsWith("'")) {
            int end = value.indexOf(value.charAt(0), 1);
            return new String[]{key, end < 0 ? value.substring(1) : value.substring(1, end)};
        }
        int comment = value.indexOf('#');
        while (comment > 0 && !Character.isWhitespace(value.charAt(comment - 1))) comment = value.indexOf('#', comment + 1);
        return new String[]{key, (comment < 0 ? value : value.substring(0, comment)).trim()};
    }

    // Helpers

    private Decision remember(Decision decision) {
        last = decision;
        return decision;
    }

    private void log(Level level, String message) {
        host.logger.log(level, "[self-update] " + message);
    }

    private void fail(String message) {
        lastError = message;
        log(Level.WARNING, message);
    }

    private static String describe(Throwable t) {
        String message = t.getMessage();
        return message == null || message.isEmpty() ? t.getClass().getSimpleName() : message;
    }

    private static void move(File from, File to) throws IOException {
        Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).replace("\r", "");
    }

    private static void write(File file, String text) throws IOException {
        file.getParentFile().mkdirs();
        File part = new File(file.getParentFile(), file.getName() + ".part");
        Files.write(part.toPath(), text.getBytes(StandardCharsets.UTF_8));
        move(part, file);
    }

    static String sha256(File file) throws IOException {
        MessageDigest digest = sha256Digest();
        try (InputStream in = Files.newInputStream(file.toPath())) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        return hex(digest.digest());
    }

    private static MessageDigest sha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] digest(byte[] bytes) {
        return sha256Digest().digest(bytes);
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(String.format(Locale.ROOT, "%02x", b));
        return out.toString();
    }

    /** A strict JSON reader: objects, arrays, strings, whole numbers, true, false, null. Nothing else. */
    static final class Json {
        private final String s;
        private int i;

        private Json(String s) {
            this.s = s;
        }

        static Object parse(String text) {
            Json json = new Json(text);
            Object value = json.value(0);
            json.space();
            if (json.i != text.length()) throw json.error("trailing characters");
            return value;
        }

        private Object value(int depth) {
            if (depth > 32) throw error("nested too deeply");
            space();
            if (i >= s.length()) throw error("unexpected end");
            char c = s.charAt(i);
            switch (c) {
                case '{': return object(depth);
                case '[': return array(depth);
                case '"': return string();
                case 't': return literal("true", Boolean.TRUE);
                case 'f': return literal("false", Boolean.FALSE);
                case 'n': return literal("null", null);
                default:
                    if (c == '-' || (c >= '0' && c <= '9')) return number();
                    throw error("unexpected character");
            }
        }

        private Map<String, Object> object(int depth) {
            Map<String, Object> out = new LinkedHashMap<>();
            i++;
            space();
            if (peek('}')) return out;
            while (true) {
                space();
                if (i >= s.length() || s.charAt(i) != '"') throw error("expected a key");
                String key = string();
                space();
                expect(':');
                if (out.containsKey(key)) throw error("duplicate key " + key);
                out.put(key, value(depth + 1));
                space();
                if (peek('}')) return out;
                expect(',');
            }
        }

        private List<Object> array(int depth) {
            List<Object> out = new ArrayList<>();
            i++;
            space();
            if (peek(']')) return out;
            while (true) {
                out.add(value(depth + 1));
                space();
                if (peek(']')) return out;
                expect(',');
            }
        }

        private String string() {
            i++;
            StringBuilder out = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw error("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return out.toString();
                if (c < 0x20) throw error("control character in string");
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (i >= s.length()) throw error("unterminated escape");
                char e = s.charAt(i++);
                switch (e) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (i + 4 > s.length()) throw error("short unicode escape");
                        try {
                            out.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw error("bad unicode escape");
                        }
                        i += 4;
                        break;
                    default: throw error("bad escape");
                }
            }
        }

        private Long number() {
            int start = i;
            if (s.charAt(i) == '-') i++;
            int digits = i;
            while (i < s.length() && Character.isDigit(s.charAt(i))) i++;
            if (i == digits || i - digits > 18) throw error("bad number");
            if (s.charAt(digits) == '0' && i - digits > 1) throw error("leading zero");
            if (i < s.length() && (s.charAt(i) == '.' || s.charAt(i) == 'e' || s.charAt(i) == 'E')) throw error("only whole numbers are allowed");
            return Long.parseLong(s.substring(start, i));
        }

        private Object literal(String word, Object value) {
            if (!s.startsWith(word, i)) throw error("unexpected word");
            i += word.length();
            return value;
        }

        private boolean peek(char c) {
            if (i < s.length() && s.charAt(i) == c) {
                i++;
                return true;
            }
            return false;
        }

        private void expect(char c) {
            if (!peek(c)) throw error("expected '" + c + "'");
        }

        private void space() {
            while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\n' || s.charAt(i) == '\r' || s.charAt(i) == '\t')) i++;
        }

        private IllegalArgumentException error(String what) {
            return new IllegalArgumentException("invalid JSON at " + i + ": " + what);
        }
    }
}
