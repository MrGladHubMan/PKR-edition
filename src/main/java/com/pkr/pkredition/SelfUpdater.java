package com.pkr.pkredition;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.moddiscovery.ModFileInfo;

public final class SelfUpdater {
    public static final String DEFAULT_GITHUB_API_BASE = "https://api.github.com";
    public static final String DEFAULT_GITHUB_RAW_BASE = "https://raw.githubusercontent.com";
    public static final long MAX_JAR_BYTES = 20_000_000L;
    public static final int CONNECT_TIMEOUT_MS = 5000;
    public static final int READ_TIMEOUT_MS = 15000;

    private static final int MAX_REDIRECTS = 3;
    private static final int HTTP_TOO_MANY_REQUESTS = 429;
    private static final Pattern STRICT_JAR_NAME = Pattern.compile(
            "^PKR-edition-[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9._-]+)?\\.jar$"
    );
    private static final Pattern EXISTING_PKR_JAR_NAME = Pattern.compile(
            "^PKR-edition-[A-Za-z0-9._-]+\\.jar$"
    );
    private static final Pattern STRICT_REPO_PATH = Pattern.compile(
            "^(?:client/client-mods|releases|dist)/[A-Za-z0-9._/-]+$"
    );
    private static final Pattern STRICT_SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final byte[] UTF8_BOM = new byte[]{(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    private static final AtomicBoolean SHUTDOWN_HOOK_ARMED = new AtomicBoolean(false);

    private SelfUpdater() {
    }

    public static final class ArtifactSpec {
        public final String filename;
        public final String repoPath;
        public final String targetPath;
        public final String sha256;
        public final long size;

        public ArtifactSpec(String filename, String repoPath, String targetPath, String sha256, long size) {
            this.filename = filename;
            this.repoPath = repoPath;
            this.targetPath = targetPath;
            this.sha256 = sha256;
            this.size = size;
        }
    }

    public static final class ManifestResult {
        public final String remoteVersion;
        public final boolean newer;
        public final ArtifactSpec artifact; // null if missing or failed security validation

        public ManifestResult(String remoteVersion, boolean newer, ArtifactSpec artifact) {
            this.remoteVersion = remoteVersion;
            this.newer = newer;
            this.artifact = artifact;
        }
    }

    public static final class StagedUpdate {
        public final String remoteVersion;
        public final Path modsDir;
        public final Path oldJar;
        public final Path stagingDir;
        public final Path stagedJar;
        public final Path targetJar;
        public final String expectedSha256;
        public final Path logFile;

        public StagedUpdate(
                String remoteVersion,
                Path modsDir,
                Path oldJar,
                Path stagingDir,
                Path stagedJar,
                Path targetJar,
                String expectedSha256,
                Path logFile
        ) {
            this.remoteVersion = remoteVersion;
            this.modsDir = modsDir;
            this.oldJar = oldJar;
            this.stagingDir = stagingDir;
            this.stagedJar = stagedJar;
            this.targetJar = targetJar;
            this.expectedSha256 = expectedSha256;
            this.logFile = logFile;
        }
    }

    public static final class CheckOutcome {
        public final String remoteVersion; // null if up-to-date or check failed
        public final StagedUpdate stagedUpdate; // non-null if downloaded, verified, and ready to apply

        public CheckOutcome(String remoteVersion, StagedUpdate stagedUpdate) {
            this.remoteVersion = remoteVersion;
            this.stagedUpdate = stagedUpdate;
        }
    }

    // Auto-migrate legacy private repo configs to the public PKR-edition repo when no token is configured
    public static String resolveEffectiveRepo(String configuredRepo, String token) {
        if (configuredRepo == null || configuredRepo.trim().isEmpty()) {
            return PkrConfig.DEFAULT_PUBLIC_REPO;
        }
        String trimmed = configuredRepo.trim();
        boolean hasToken = token != null && !token.trim().isEmpty();
        if (!hasToken && PkrConfig.LEGACY_PRIVATE_REPO.equalsIgnoreCase(trimmed)) {
            return PkrConfig.DEFAULT_PUBLIC_REPO;
        }
        return trimmed;
    }

    public static CheckOutcome checkAndStageForProduction(
            String repo,
            String branch,
            Path gameDir,
            String token,
            boolean autoUpdateEnabled
    ) {
        Path currentJar = discoverCurrentJarPath();
        CheckOutcome outcome = checkAndStage(
                DEFAULT_GITHUB_API_BASE,
                DEFAULT_GITHUB_RAW_BASE,
                repo,
                branch,
                PkrEditionMod.VERSION,
                gameDir,
                currentJar,
                token,
                autoUpdateEnabled
        );
        if (outcome != null && outcome.stagedUpdate != null) {
            armShutdownHook(outcome.stagedUpdate);
        }
        return outcome;
    }

    public static CheckOutcome checkAndStage(
            String apiBaseUrl,
            String repo,
            String branch,
            String currentVersion,
            Path gameDir,
            Path currentJar,
            String token,
            boolean autoUpdateEnabled
    ) {
        return checkAndStage(
                apiBaseUrl,
                DEFAULT_GITHUB_RAW_BASE,
                repo,
                branch,
                currentVersion,
                gameDir,
                currentJar,
                token,
                autoUpdateEnabled
        );
    }

    public static CheckOutcome checkAndStage(
            String apiBaseUrl,
            String rawBaseUrl,
            String repo,
            String branch,
            String currentVersion,
            Path gameDir,
            Path currentJar,
            String token,
            boolean autoUpdateEnabled
    ) {
        String cleanToken = (token != null && !token.trim().isEmpty()) ? token.trim() : null;
        String effectiveRepo = resolveEffectiveRepo(repo, cleanToken);
        if (!isValidRepo(effectiveRepo) || branch == null || branch.trim().isEmpty() || apiBaseUrl == null) {
            return null;
        }

        try {
            String cleanBranch = branch.trim();
            String encodedBranch = URLEncoder.encode(cleanBranch, "UTF-8");
            String manifestApiUrl = trimTrailingSlash(apiBaseUrl)
                    + "/repos/" + effectiveRepo
                    + "/contents/version.json?ref=" + encodedBranch;
            String manifestRawUrl = (rawBaseUrl != null && !rawBaseUrl.trim().isEmpty())
                    ? trimTrailingSlash(rawBaseUrl) + "/" + effectiveRepo + "/" + encodePathSegments(cleanBranch) + "/version.json"
                    : null;

            byte[] manifestBytes = fetchBytes(manifestApiUrl, manifestRawUrl, cleanToken, 2_000_000L);
            if (manifestBytes == null) {
                return null;
            }

            String jsonBody = new String(manifestBytes, StandardCharsets.UTF_8);
            ManifestResult manifest = parseAndValidateManifest(jsonBody, currentVersion);
            if (manifest == null || !manifest.newer) {
                return null;
            }

            if (!autoUpdateEnabled || manifest.artifact == null || gameDir == null || currentJar == null) {
                return new CheckOutcome(manifest.remoteVersion, null);
            }

            Path validatedOldJar = validateCurrentJarInMods(gameDir, currentJar);
            if (validatedOldJar == null) {
                return new CheckOutcome(manifest.remoteVersion, null);
            }

            Path modsDir = validatedOldJar.getParent();
            Path targetJar = modsDir.resolve(manifest.artifact.filename);
            if (!modsDir.equals(targetJar.getParent())) {
                return new CheckOutcome(manifest.remoteVersion, null);
            }
            if (targetJar.equals(validatedOldJar)
                    || validatedOldJar.getFileName().toString().equalsIgnoreCase(manifest.artifact.filename)) {
                return new CheckOutcome(manifest.remoteVersion, null);
            }

            Path stagingDir = gameDir.toAbsolutePath().normalize()
                    .resolve("config")
                    .resolve("pkredition-updates");
            Files.createDirectories(stagingDir);

            Path stagedJar = stagingDir.resolve(manifest.artifact.filename);
            Path logFile = stagingDir.resolve("last-update.log");

            if (!isVerifiedModJar(stagedJar, manifest.artifact.size, manifest.artifact.sha256)) {
                String encodedRepoPath = encodePathSegments(manifest.artifact.repoPath);
                String jarApiUrl = trimTrailingSlash(apiBaseUrl)
                        + "/repos/" + effectiveRepo
                        + "/contents/" + encodedRepoPath
                        + "?ref=" + encodedBranch;
                String jarRawUrl = (rawBaseUrl != null && !rawBaseUrl.trim().isEmpty())
                        ? trimTrailingSlash(rawBaseUrl) + "/" + effectiveRepo + "/" + encodePathSegments(cleanBranch) + "/" + encodedRepoPath
                        : null;

                boolean ok = downloadAndVerifyToStage(jarApiUrl, jarRawUrl, cleanToken, stagingDir, stagedJar, manifest.artifact);
                if (!ok) {
                    return new CheckOutcome(manifest.remoteVersion, null);
                }
            }

            StagedUpdate staged = new StagedUpdate(
                    manifest.remoteVersion,
                    modsDir,
                    validatedOldJar,
                    stagingDir,
                    stagedJar,
                    targetJar,
                    manifest.artifact.sha256,
                    logFile
            );
            return new CheckOutcome(manifest.remoteVersion, staged);
        } catch (Exception ex) {
            PkrEditionMod.LOGGER.debug("PKR edition self-update check skipped: {}", ex.getMessage());
            return null;
        }
    }

    public static ManifestResult parseAndValidateManifest(String jsonBody, String currentVersion) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement rootElement = new JsonParser().parse(jsonBody);
            if (rootElement == null || !rootElement.isJsonObject()) {
                return null;
            }
            JsonObject root = rootElement.getAsJsonObject();
            String remoteVersion = getOptionalString(root, "pkrEditionVersion");
            if (remoteVersion == null) {
                return null;
            }
            boolean newer = UpdateChecker.isNewerVersion(remoteVersion, currentVersion);
            if (!newer) {
                return new ManifestResult(remoteVersion, false, null);
            }

            ArtifactSpec artifact = null;
            if (root.has("client") && root.get("client").isJsonObject()) {
                JsonObject client = root.get("client").getAsJsonObject();
                if (client.has("requiredMods") && client.get("requiredMods").isJsonArray()) {
                    JsonArray mods = client.get("requiredMods").getAsJsonArray();
                    for (int i = 0; i < mods.size(); i++) {
                        JsonElement el = mods.get(i);
                        if (el == null || !el.isJsonObject()) {
                            continue;
                        }
                        JsonObject modObj = el.getAsJsonObject();
                        String name = getOptionalString(modObj, "name");
                        String targetPath = getOptionalString(modObj, "targetPath");
                        if (!looksLikePkrEntry(name, targetPath)) {
                            continue;
                        }
                        String repoPath = getOptionalString(modObj, "repoPath");
                        String sha256 = getOptionalString(modObj, "sha256");
                        long size = getOptionalLong(modObj, "size");
                        ArtifactSpec validated = validateArtifact(name, repoPath, targetPath, sha256, size);
                        if (validated != null) {
                            String expectedFileName = "PKR-edition-" + normalizeVersionForFilename(remoteVersion) + ".jar";
                            if (validated.filename.equals(expectedFileName)) {
                                artifact = validated;
                            }
                        }
                        break;
                    }
                }
            }
            return new ManifestResult(remoteVersion, true, artifact);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static boolean looksLikePkrEntry(String name, String targetPath) {
        if (name != null && name.startsWith("PKR-edition-")) {
            return true;
        }
        return targetPath != null && targetPath.contains("PKR-edition-");
    }

    public static ArtifactSpec validateArtifact(
            String name,
            String repoPath,
            String targetPath,
            String sha256,
            long size
    ) {
        if (name == null || repoPath == null || targetPath == null || sha256 == null) {
            return null;
        }
        String cleanName = name.trim();
        String cleanRepoPath = repoPath.trim();
        String cleanTargetPath = targetPath.trim();
        String cleanSha = sha256.trim().toLowerCase(Locale.ROOT);

        if (!STRICT_JAR_NAME.matcher(cleanName).matches()) {
            return null;
        }
        if (cleanRepoPath.contains("..") || cleanRepoPath.contains("\\")
                || !STRICT_REPO_PATH.matcher(cleanRepoPath).matches()
                || !cleanRepoPath.endsWith("/" + cleanName)) {
            return null;
        }
        if (!cleanTargetPath.equals("mods/" + cleanName)) {
            return null;
        }
        if (!STRICT_SHA256.matcher(cleanSha).matches()) {
            return null;
        }
        if (size <= 0L || size > MAX_JAR_BYTES) {
            return null;
        }
        return new ArtifactSpec(cleanName, cleanRepoPath, cleanTargetPath, cleanSha, size);
    }

    public static Path discoverCurrentJarPath() {
        try {
            ModList modList = ModList.get();
            if (modList == null) {
                return null;
            }
            ModFileInfo info = modList.getModFileById(PkrEditionMod.MOD_ID);
            if (info == null || info.getFile() == null) {
                return null;
            }
            return info.getFile().getFilePath();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Path validateCurrentJarInMods(Path gameDir, Path currentJar) {
        if (gameDir == null || currentJar == null) {
            return null;
        }
        try {
            Path modsDir = gameDir.resolve("mods");
            if (!Files.isDirectory(modsDir) || !Files.isRegularFile(currentJar)) {
                return null;
            }
            Path realModsDir = modsDir.toRealPath();
            Path realCurrentJar = currentJar.toRealPath();
            Path parent = realCurrentJar.getParent();
            if (parent == null || !parent.equals(realModsDir)) {
                return null;
            }
            String fileName = realCurrentJar.getFileName().toString();
            if (!EXISTING_PKR_JAR_NAME.matcher(fileName).matches()) {
                return null;
            }
            return realCurrentJar;
        } catch (IOException ex) {
            return null;
        }
    }

    private static boolean downloadAndVerifyToStage(
            String jarApiUrl,
            String jarRawUrl,
            String token,
            Path stagingDir,
            Path stagedJar,
            ArtifactSpec spec
    ) {
        Path partFile = stagingDir.resolve(spec.filename + ".part");
        boolean moved = false;
        try {
            Files.deleteIfExists(partFile);
            HttpURLConnection conn = openWithPublicRateLimitFallback(jarApiUrl, jarRawUrl, token);
            if (conn == null) {
                return false;
            }
            try {
                int status = conn.getResponseCode();
                if (status != HttpURLConnection.HTTP_OK) {
                    PkrEditionMod.LOGGER.debug("PKR edition JAR download returned HTTP {}", status);
                    return false;
                }

                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                long totalRead = 0L;
                byte[] buffer = new byte[8192];

                try (InputStream in = new BufferedInputStream(conn.getInputStream());
                     OutputStream out = new FileOutputStream(partFile.toFile())) {
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        totalRead += read;
                        if (totalRead > spec.size || totalRead > MAX_JAR_BYTES) {
                            PkrEditionMod.LOGGER.debug("PKR edition download exceeded expected size {}", spec.size);
                            return false;
                        }
                        digest.update(buffer, 0, read);
                        out.write(buffer, 0, read);
                    }
                }

                if (totalRead != spec.size) {
                    PkrEditionMod.LOGGER.debug("PKR edition size mismatch: got {}, expected {}", totalRead, spec.size);
                    return false;
                }

                String actualSha = bytesToHex(digest.digest());
                if (!actualSha.equalsIgnoreCase(spec.sha256)) {
                    PkrEditionMod.LOGGER.debug("PKR edition SHA-256 mismatch");
                    return false;
                }

                if (!hasValidZipHeaderAndModsToml(partFile)) {
                    PkrEditionMod.LOGGER.debug("PKR edition downloaded artifact failed ZIP/mods.toml validation");
                    return false;
                }

                moveAtomically(partFile, stagedJar);
                moved = true;
                return true;
            } finally {
                conn.disconnect();
            }
        } catch (Exception ex) {
            PkrEditionMod.LOGGER.debug("PKR edition staging failed: {}", ex.getMessage());
            return false;
        } finally {
            if (!moved) {
                try {
                    Files.deleteIfExists(partFile);
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    public static boolean isVerifiedModJar(Path file, long expectedSize, String expectedSha256) {
        if (file == null || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            if (Files.size(file) != expectedSize) {
                return false;
            }
            String actualSha = computeSha256(file);
            if (!actualSha.equalsIgnoreCase(expectedSha256)) {
                return false;
            }
            return hasValidZipHeaderAndModsToml(file);
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean hasValidZipHeaderAndModsToml(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            byte[] header = new byte[4];
            try (InputStream is = new FileInputStream(file.toFile())) {
                if (is.read(header) != 4) {
                    return false;
                }
            }
            if (header[0] != 0x50 || header[1] != 0x4B || header[2] != 0x03 || header[3] != 0x04) {
                return false;
            }
            try (ZipFile zf = new ZipFile(file.toFile())) {
                ZipEntry modsToml = zf.getEntry("META-INF/mods.toml");
                return modsToml != null && !modsToml.isDirectory();
            }
        } catch (Exception ex) {
            return false;
        }
    }

    public static boolean armShutdownHook(final StagedUpdate update) {
        if (update == null) {
            return false;
        }
        if (!SHUTDOWN_HOOK_ARMED.compareAndSet(false, true)) {
            return true;
        }
        Thread hook = new Thread(() -> applyOnShutdown(update), "PKR-Edition-AutoApply");
        Runtime.getRuntime().addShutdownHook(hook);
        return true;
    }

    private static void applyOnShutdown(StagedUpdate update) {
        try {
            if (isWindows()) {
                launchWindowsApplyHelper(update, getCurrentPid());
            } else {
                applyUpdateDirect(update);
            }
        } catch (Exception ex) {
            PkrEditionMod.LOGGER.debug("PKR edition shutdown apply failed: {}", ex.getMessage());
        }
    }

    // Writes apply-update.ps1 with UTF-8 BOM and launches it detached with explicit args
    public static Process launchWindowsApplyHelper(StagedUpdate update, long parentPid) throws IOException {
        Files.createDirectories(update.stagingDir);
        Path scriptPath = update.stagingDir.resolve("apply-update.ps1");
        writeUtf8WithBom(scriptPath, buildApplyPowerShellScript());

        ProcessBuilder pb = new ProcessBuilder(
                "powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-WindowStyle", "Hidden",
                "-ExecutionPolicy", "Bypass",
                "-File", scriptPath.toAbsolutePath().toString(),
                "-ParentPid", Long.toString(parentPid),
                "-ModsDir", update.modsDir.toAbsolutePath().toString(),
                "-OldJar", update.oldJar.toAbsolutePath().toString(),
                "-StagedJar", update.stagedJar.toAbsolutePath().toString(),
                "-TargetJar", update.targetJar.toAbsolutePath().toString(),
                "-ExpectedSha256", update.expectedSha256.toLowerCase(Locale.ROOT),
                "-LogFile", update.logFile.toAbsolutePath().toString()
        );
        pb.redirectErrorStream(true);
        pb.redirectOutput(new File("NUL"));
        return pb.start();
    }

    // Direct Java swap fallback for Linux/macOS
    public static boolean applyUpdateDirect(StagedUpdate update) {
        try {
            if (!Files.isRegularFile(update.stagedJar)) {
                appendLog(update.logFile, "ERROR: Staged JAR missing");
                return false;
            }
            String stagedSha = computeSha256(update.stagedJar);
            if (!stagedSha.equalsIgnoreCase(update.expectedSha256)) {
                appendLog(update.logFile, "ERROR: Staged JAR SHA-256 mismatch");
                return false;
            }

            Path realModsDir = update.modsDir.toRealPath();
            String targetName = update.targetJar.getFileName().toString();
            if (!STRICT_JAR_NAME.matcher(targetName).matches()) {
                appendLog(update.logFile, "ERROR: Target JAR name rejected");
                return false;
            }
            Path resolvedTarget = realModsDir.resolve(targetName);

            try (DirectoryStream<Path> stream = Files.newDirectoryStream(realModsDir, "PKR-edition-*.jar")) {
                for (Path existing : stream) {
                    if (!existing.equals(resolvedTarget)) {
                        Files.deleteIfExists(existing);
                    }
                }
            }
            if (!update.oldJar.equals(resolvedTarget)) {
                Files.deleteIfExists(update.oldJar);
            }

            Files.copy(update.stagedJar, resolvedTarget, StandardCopyOption.REPLACE_EXISTING);
            String finalSha = computeSha256(resolvedTarget);
            if (!finalSha.equalsIgnoreCase(update.expectedSha256)) {
                Files.deleteIfExists(resolvedTarget);
                appendLog(update.logFile, "ERROR: Final JAR SHA-256 verification failed");
                return false;
            }

            Files.deleteIfExists(update.stagedJar);
            appendLog(update.logFile, "SUCCESS: Updated PKR edition to " + targetName + " (sha256=" + finalSha + ")");
            return true;
        } catch (Exception ex) {
            appendLog(update.logFile, "ERROR: " + ex.getMessage());
            return false;
        }
    }

    // Uses [System.IO.*] calls so paths containing [brackets] (e.g. CurseForge instances) never break
    public static String buildApplyPowerShellScript() {
        return ""
                + "param(\r\n"
                + "    [int]$ParentPid,\r\n"
                + "    [string]$ModsDir,\r\n"
                + "    [string]$OldJar,\r\n"
                + "    [string]$StagedJar,\r\n"
                + "    [string]$TargetJar,\r\n"
                + "    [string]$ExpectedSha256,\r\n"
                + "    [string]$LogFile\r\n"
                + ")\r\n"
                + "\r\n"
                + "$ErrorActionPreference = 'Stop'\r\n"
                + "\r\n"
                + "function Write-UpdateLog([string]$Message) {\r\n"
                + "    try {\r\n"
                + "        $ts = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')\r\n"
                + "        $enc = New-Object System.Text.UTF8Encoding($false)\r\n"
                + "        [System.IO.File]::AppendAllText($LogFile, \"[$ts] $Message`r`n\", $enc)\r\n"
                + "    } catch { }\r\n"
                + "}\r\n"
                + "\r\n"
                + "function Get-Sha256Hex([string]$Path) {\r\n"
                + "    $sha = [System.Security.Cryptography.SHA256]::Create()\r\n"
                + "    $fs = [System.IO.File]::OpenRead($Path)\r\n"
                + "    try {\r\n"
                + "        $hashBytes = $sha.ComputeHash($fs)\r\n"
                + "        return ([System.BitConverter]::ToString($hashBytes).Replace('-', '').ToLowerInvariant())\r\n"
                + "    } finally {\r\n"
                + "        $fs.Dispose()\r\n"
                + "        $sha.Dispose()\r\n"
                + "    }\r\n"
                + "}\r\n"
                + "\r\n"
                + "function Remove-FileWithRetry([string]$Path) {\r\n"
                + "    for ($i = 0; $i -lt 15; $i++) {\r\n"
                + "        if (-not [System.IO.File]::Exists($Path)) { return $true }\r\n"
                + "        try {\r\n"
                + "            [System.IO.File]::Delete($Path)\r\n"
                + "            if (-not [System.IO.File]::Exists($Path)) { return $true }\r\n"
                + "        } catch { }\r\n"
                + "        Start-Sleep -Milliseconds 200\r\n"
                + "    }\r\n"
                + "    return (-not [System.IO.File]::Exists($Path))\r\n"
                + "}\r\n"
                + "\r\n"
                + "try {\r\n"
                + "    if ($ParentPid -gt 0) {\r\n"
                + "        $deadline = [DateTime]::UtcNow.AddSeconds(30)\r\n"
                + "        while ([DateTime]::UtcNow -lt $deadline) {\r\n"
                + "            $alive = $false\r\n"
                + "            try {\r\n"
                + "                $p = [System.Diagnostics.Process]::GetProcessById($ParentPid)\r\n"
                + "                if ($null -ne $p -and -not $p.HasExited) { $alive = $true }\r\n"
                + "            } catch {\r\n"
                + "                $alive = $false\r\n"
                + "            }\r\n"
                + "            if (-not $alive) { break }\r\n"
                + "            Start-Sleep -Milliseconds 250\r\n"
                + "        }\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    $expected = $ExpectedSha256.Trim().ToLowerInvariant()\r\n"
                + "    if (-not [System.IO.File]::Exists($StagedJar)) {\r\n"
                + "        Write-UpdateLog 'ERROR: Staged JAR missing.'\r\n"
                + "        exit 1\r\n"
                + "    }\r\n"
                + "    $stagedHash = Get-Sha256Hex $StagedJar\r\n"
                + "    if ($stagedHash -ne $expected) {\r\n"
                + "        Write-UpdateLog \"ERROR: Staged JAR SHA-256 mismatch ($stagedHash != $expected).\"\r\n"
                + "        exit 1\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    $modsFull = [System.IO.Path]::GetFullPath($ModsDir).TrimEnd('\\', '/')\r\n"
                + "    $oldFull = [System.IO.Path]::GetFullPath($OldJar)\r\n"
                + "    $targetFull = [System.IO.Path]::GetFullPath($TargetJar)\r\n"
                + "    $oldParent = [System.IO.Path]::GetDirectoryName($oldFull).TrimEnd('\\', '/')\r\n"
                + "    $targetParent = [System.IO.Path]::GetDirectoryName($targetFull).TrimEnd('\\', '/')\r\n"
                + "    $oldName = [System.IO.Path]::GetFileName($oldFull)\r\n"
                + "    $targetName = [System.IO.Path]::GetFileName($targetFull)\r\n"
                + "\r\n"
                + "    if ($oldParent -ine $modsFull -or $targetParent -ine $modsFull) {\r\n"
                + "        Write-UpdateLog 'ERROR: Refusing swap outside mods directory.'\r\n"
                + "        exit 1\r\n"
                + "    }\r\n"
                + "    if ($oldName -notmatch '^PKR-edition-[A-Za-z0-9._-]+\\.jar$' -or $targetName -notmatch '^PKR-edition-[0-9]+\\.[0-9]+\\.[0-9]+(?:-[A-Za-z0-9._-]+)?\\.jar$') {\r\n"
                + "        Write-UpdateLog 'ERROR: Refusing non-PKR JAR filename.'\r\n"
                + "        exit 1\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    if ($oldFull -ine $targetFull -and [System.IO.File]::Exists($oldFull)) {\r\n"
                + "        if (-not (Remove-FileWithRetry $oldFull)) {\r\n"
                + "            Write-UpdateLog \"ABORT: Old JAR still locked ($oldName); skipped copy to prevent duplicates.\"\r\n"
                + "            exit 1\r\n"
                + "        }\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    $existingPkr = [System.IO.Directory]::GetFiles($modsFull, 'PKR-edition-*.jar')\r\n"
                + "    foreach ($file in $existingPkr) {\r\n"
                + "        $full = [System.IO.Path]::GetFullPath($file)\r\n"
                + "        if ($full -ine $targetFull) {\r\n"
                + "            if (-not (Remove-FileWithRetry $full)) {\r\n"
                + "                $staleName = [System.IO.Path]::GetFileName($full)\r\n"
                + "                Write-UpdateLog \"ABORT: Stale JAR still locked ($staleName); skipped copy to prevent duplicates.\"\r\n"
                + "                exit 1\r\n"
                + "            }\r\n"
                + "        }\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    [System.IO.File]::Copy($StagedJar, $targetFull, $true)\r\n"
                + "    $targetHash = Get-Sha256Hex $targetFull\r\n"
                + "    if ($targetHash -ne $expected) {\r\n"
                + "        Remove-FileWithRetry $targetFull | Out-Null\r\n"
                + "        Write-UpdateLog \"ERROR: Installed JAR SHA-256 mismatch ($targetHash != $expected).\"\r\n"
                + "        exit 1\r\n"
                + "    }\r\n"
                + "\r\n"
                + "    try { [System.IO.File]::Delete($StagedJar) } catch { }\r\n"
                + "    Write-UpdateLog \"SUCCESS: Updated PKR edition to $targetName (sha256=$targetHash)\"\r\n"
                + "} catch {\r\n"
                + "    Write-UpdateLog \"ERROR: $($_.Exception.Message)\"\r\n"
                + "    exit 1\r\n"
                + "} finally {\r\n"
                + "    try {\r\n"
                + "        if ($PSCommandPath -and [System.IO.File]::Exists($PSCommandPath)) {\r\n"
                + "            [System.IO.File]::Delete($PSCommandPath)\r\n"
                + "        }\r\n"
                + "    } catch { }\r\n"
                + "}\r\n";
    }

    public static long getCurrentPid() {
        String jvmName = ManagementFactory.getRuntimeMXBean().getName();
        if (jvmName != null) {
            int at = jvmName.indexOf('@');
            if (at > 0) {
                try {
                    return Long.parseLong(jvmName.substring(0, at).trim());
                } catch (NumberFormatException ignored) {
                    // fall through
                }
            }
        }
        return -1L;
    }

    public static boolean isWindows() {
        String os = System.getProperty("os.name", "");
        return os.toLowerCase(Locale.ROOT).startsWith("win");
    }

    public static String computeSha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[8192];
        try (InputStream is = new FileInputStream(file.toFile())) {
            int read;
            while ((read = is.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return bytesToHex(digest.digest());
    }

    private static byte[] fetchBytes(String apiUrl, String rawFallbackUrl, String token, long maxBytes) throws IOException {
        HttpURLConnection conn = openWithPublicRateLimitFallback(apiUrl, rawFallbackUrl, token);
        if (conn == null) {
            return null;
        }
        try {
            int status = conn.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                PkrEditionMod.LOGGER.debug("PKR edition HTTP GET returned {}", status);
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            long total = 0L;
            try (InputStream in = conn.getInputStream()) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    total += read;
                    if (total > maxBytes) {
                        return null;
                    }
                    out.write(buf, 0, read);
                }
            }
            return out.toByteArray();
        } finally {
            conn.disconnect();
        }
    }

    // Fall back to raw.githubusercontent.com on public 403/429 rate limits when unauthenticated
    private static HttpURLConnection openWithPublicRateLimitFallback(
            String apiUrl,
            String rawFallbackUrl,
            String token
    ) throws IOException {
        HttpURLConnection conn = openAuthorizedConnection(apiUrl, token, true);
        if (conn == null) {
            return null;
        }
        int status = conn.getResponseCode();
        if (status == HttpURLConnection.HTTP_OK) {
            return conn;
        }
        boolean publicRateLimited = (token == null || token.isEmpty())
                && rawFallbackUrl != null
                && (status == HttpURLConnection.HTTP_FORBIDDEN || status == HTTP_TOO_MANY_REQUESTS);
        if (publicRateLimited) {
            conn.disconnect();
            PkrEditionMod.LOGGER.debug("GitHub API returned HTTP {}; falling back to public raw endpoint", status);
            return openAuthorizedConnection(rawFallbackUrl, null, false);
        }
        return conn;
    }

    public static int effectivePort(URI uri) {
        if (uri == null) {
            return -1;
        }
        int port = uri.getPort();
        if (port != -1) {
            return port;
        }
        String scheme = uri.getScheme();
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        return -1;
    }

    public static boolean isSameOrigin(URI first, URI second) {
        if (first == null || second == null) {
            return false;
        }
        String s1 = first.getScheme();
        String s2 = second.getScheme();
        String h1 = first.getHost();
        String h2 = second.getHost();
        if (s1 == null || s2 == null || h1 == null || h2 == null) {
            return false;
        }
        return s1.equalsIgnoreCase(s2)
                && h1.equalsIgnoreCase(h2)
                && effectivePort(first) == effectivePort(second);
    }

    // Block HTTPS->HTTP downgrade redirects even on the same host
    public static boolean isAllowedRedirectTarget(URI initialUri, URI nextUri) {
        if (initialUri == null || nextUri == null) {
            return false;
        }
        String initScheme = initialUri.getScheme();
        String nextScheme = nextUri.getScheme();
        String nextHost = nextUri.getHost();
        if (initScheme == null || nextScheme == null || nextHost == null) {
            return false;
        }
        if ("https".equalsIgnoreCase(initScheme)) {
            return "https".equalsIgnoreCase(nextScheme);
        }
        if ("https".equalsIgnoreCase(nextScheme)) {
            return true;
        }
        return "http".equalsIgnoreCase(nextScheme)
                && initialUri.getHost() != null
                && initialUri.getHost().equalsIgnoreCase(nextHost);
    }

    private static HttpURLConnection openAuthorizedConnection(
            String initialUrl,
            String token,
            boolean isGithubApi
    ) throws IOException {
        URI initialUri = URI.create(initialUrl);
        URI currentUri = initialUri;

        for (int redirect = 0; redirect <= MAX_REDIRECTS; redirect++) {
            URL url = currentUri.toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", "PKR-edition/" + PkrEditionMod.VERSION);
            if (isGithubApi) {
                conn.setRequestProperty("Accept", "application/vnd.github.raw+json");
                conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            } else {
                conn.setRequestProperty("Accept", "*/*");
            }
            // Strictly attach Authorization ONLY when token is present AND scheme + host + effective port match initial origin
            if (token != null && !token.isEmpty() && isSameOrigin(initialUri, currentUri)) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }

            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == 307
                    || status == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.trim().isEmpty()) {
                    return null;
                }
                URI nextUri = currentUri.resolve(location.trim());
                if (!isAllowedRedirectTarget(initialUri, nextUri)) {
                    PkrEditionMod.LOGGER.debug("Blocked disallowed redirect target scheme/origin");
                    return null;
                }
                currentUri = nextUri;
                continue;
            }
            return conn;
        }
        return null;
    }

    private static String normalizeVersionForFilename(String raw) {
        String s = raw.trim();
        if (s.startsWith("v") || s.startsWith("V")) {
            s = s.substring(1).trim();
        }
        int plus = s.indexOf('+');
        if (plus >= 0) {
            s = s.substring(0, plus);
        }
        return s;
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void writeUtf8WithBom(Path file, String content) throws IOException {
        byte[] body = content.getBytes(StandardCharsets.UTF_8);
        try (OutputStream out = new FileOutputStream(file.toFile())) {
            out.write(UTF8_BOM);
            out.write(body);
        }
    }

    private static void appendLog(Path logFile, String message) {
        if (logFile == null) {
            return;
        }
        try {
            String line = message + "\n";
            try (OutputStream out = new FileOutputStream(logFile.toFile(), true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static String encodePathSegments(String repoPath) throws IOException {
        String[] segments = repoPath.split("/");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(URLEncoder.encode(segments[i], "UTF-8").replace("+", "%20"));
        }
        return sb.toString();
    }

    private static String trimTrailingSlash(String base) {
        String s = base.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static boolean isValidRepo(String repo) {
        if (repo == null) {
            return false;
        }
        String trimmed = repo.trim();
        int slash = trimmed.indexOf('/');
        return slash > 0
                && slash == trimmed.lastIndexOf('/')
                && slash < trimmed.length() - 1
                && !trimmed.contains("..")
                && !trimmed.contains(" ");
    }

    private static String getOptionalString(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return null;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        String value = el.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    private static long getOptionalLong(JsonObject obj, String key) {
        if (obj == null || !obj.has(key)) {
            return -1L;
        }
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return -1L;
        }
        try {
            return el.getAsLong();
        } catch (RuntimeException ex) {
            return -1L;
        }
    }

    private static String bytesToHex(byte[] bytes) {
        char[] hexChars = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = hexChars[v >>> 4];
            out[i * 2 + 1] = hexChars[v & 0x0F];
        }
        return new String(out);
    }
}
