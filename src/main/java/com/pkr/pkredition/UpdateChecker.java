package com.pkr.pkredition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.util.Util;
import net.minecraft.util.text.IFormattableTextComponent;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraftforge.fml.loading.FMLPaths;

public final class UpdateChecker {
    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean NOTIFIED = new AtomicBoolean(false);
    private static volatile String availableVersion = null;
    private static volatile boolean stagedForAutoApply = false;

    private UpdateChecker() {
    }

    public static void startAsyncCheckIfEnabled() {
        if (!PkrConfig.isUpdateCheckEnabled()) {
            return;
        }
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }

        final String repo = PkrConfig.getGithubRepo();
        final String branch = PkrConfig.getGithubBranch();
        final boolean autoUpdate = PkrConfig.isAutoUpdateEnabled();
        final Path gameDir = resolveGameDir();

        Thread thread = new Thread(() -> runCheck(repo, branch, gameDir, autoUpdate), "PKR-Edition-UpdateChecker");
        thread.setDaemon(true);
        thread.start();
    }

    public static void tryNotifyPlayer(ClientPlayerEntity player) {
        String remote = availableVersion;
        if (remote == null || player == null) {
            return;
        }
        if (!NOTIFIED.compareAndSet(false, true)) {
            return;
        }

        IFormattableTextComponent message;
        if (stagedForAutoApply) {
            message = new TranslationTextComponent("pkredition.update.staged", remote)
                    .func_240699_a_(TextFormatting.GREEN);
        } else {
            message = new TranslationTextComponent(
                    "pkredition.update.available",
                    PkrEditionMod.VERSION,
                    remote
            ).func_240699_a_(TextFormatting.GOLD);
        }

        player.func_145747_a(message, Util.field_240973_b_);
    }

    private static void runCheck(String repo, String branch, Path gameDir, boolean autoUpdate) {
        try {
            String token = readToken(
                    gameDir,
                    System.getenv("HAITY_GITHUB_TOKEN"),
                    System.getenv("GITHUB_TOKEN")
            );
            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStageForProduction(
                    repo,
                    branch,
                    gameDir,
                    token,
                    autoUpdate
            );
            if (outcome == null || outcome.remoteVersion == null) {
                return;
            }
            stagedForAutoApply = (outcome.stagedUpdate != null);
            availableVersion = outcome.remoteVersion;

            if (stagedForAutoApply) {
                PkrEditionMod.LOGGER.info("PKR edition {} staged; will apply when Minecraft closes.", outcome.remoteVersion);
            } else {
                PkrEditionMod.LOGGER.info("PKR edition update available: {} -> {}", PkrEditionMod.VERSION, outcome.remoteVersion);
            }
        } catch (Exception ex) {
            PkrEditionMod.LOGGER.debug("Update check skipped: {}", ex.getMessage());
        }
    }

    private static Path resolveGameDir() {
        try {
            Minecraft mc = Minecraft.func_71410_x();
            if (mc != null && mc.field_71412_D != null) {
                return mc.field_71412_D.toPath();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            return FMLPaths.GAMEDIR.get();
        } catch (RuntimeException ignored) {
            return new File(".").toPath();
        }
    }

    // Optional token lookup for private repos (not needed for the default public repo)
    public static String readToken(Path gameDir, String haityEnvToken, String githubEnvToken) {
        if (gameDir != null) {
            String fromConfig = readTokenFile(gameDir.resolve("config").resolve("pkredition_token.txt"));
            if (fromConfig != null) {
                return fromConfig;
            }
            String fromRoot = readTokenFile(gameDir.resolve("github_token.txt"));
            if (fromRoot != null) {
                return fromRoot;
            }
        }
        String fromHaityEnv = sanitizeToken(haityEnvToken);
        if (fromHaityEnv != null) {
            return fromHaityEnv;
        }
        return sanitizeToken(githubEnvToken);
    }

    private static String readTokenFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String line : lines) {
                String cleaned = sanitizeToken(line);
                if (cleaned != null && !cleaned.startsWith("#")) {
                    return cleaned;
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String sanitizeToken(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (!trimmed.isEmpty() && trimmed.charAt(0) == '\uFEFF') {
            trimmed = trimmed.substring(1).trim();
        }
        return trimmed.isEmpty() ? null : trimmed;
    }

    public static String parseRemoteVersion(String jsonBody) {
        if (jsonBody == null || jsonBody.trim().isEmpty()) {
            return null;
        }
        try {
            JsonElement rootElement = new JsonParser().parse(jsonBody);
            if (rootElement == null || !rootElement.isJsonObject()) {
                return null;
            }
            JsonObject obj = rootElement.getAsJsonObject();
            if (!obj.has("pkrEditionVersion")) {
                return null;
            }
            JsonElement verEl = obj.get("pkrEditionVersion");
            if (verEl == null || !verEl.isJsonPrimitive()) {
                return null;
            }
            String version = verEl.getAsString().trim();
            return version.isEmpty() ? null : version;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static boolean isNewerVersion(String remoteVersion, String currentVersion) {
        return compareSemver(remoteVersion, currentVersion) > 0;
    }

    public static int compareSemver(String left, String right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return -1;
        }
        if (right == null) {
            return 1;
        }

        String a = normalizeVersion(left);
        String b = normalizeVersion(right);

        int aDash = a.indexOf('-');
        int bDash = b.indexOf('-');
        String aCore = aDash >= 0 ? a.substring(0, aDash) : a;
        String bCore = bDash >= 0 ? b.substring(0, bDash) : b;
        String aPre = aDash >= 0 ? a.substring(aDash + 1) : "";
        String bPre = bDash >= 0 ? b.substring(bDash + 1) : "";

        String[] aParts = aCore.split("\\.");
        String[] bParts = bCore.split("\\.");
        int maxLen = Math.max(aParts.length, bParts.length);

        for (int i = 0; i < maxLen; i++) {
            int ai = i < aParts.length ? parseIntSafe(aParts[i]) : 0;
            int bi = i < bParts.length ? parseIntSafe(bParts[i]) : 0;
            if (ai != bi) {
                return Integer.compare(ai, bi);
            }
        }

        if (aPre.isEmpty() && !bPre.isEmpty()) {
            return 1;
        }
        if (!aPre.isEmpty() && bPre.isEmpty()) {
            return -1;
        }
        return aPre.compareToIgnoreCase(bPre);
    }

    private static String normalizeVersion(String raw) {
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

    private static int parseIntSafe(String part) {
        try {
            return Integer.parseInt(part.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }
}
