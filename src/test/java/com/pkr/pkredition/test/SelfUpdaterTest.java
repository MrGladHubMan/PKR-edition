package com.pkr.pkredition.test;

import com.pkr.pkredition.SelfUpdater;
import com.pkr.pkredition.UpdateChecker;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public final class SelfUpdaterTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        // Helper sub-mode used by the live file-lock E2E test to hold a real OS file lock on Windows
        if (args.length >= 3 && "--hold-lock".equals(args[0])) {
            runLockHolder(args[1], Long.parseLong(args[2]));
            return;
        }

        testStrictSecurityValidation();
        testRedirectDowngradeAndAuthStripping();
        testVersionArtifactMismatchFallsBackToNotifyOnly();
        testBadShaRejectedAndPartCleaned();
        testInvalidZipMissingModsTomlRejected();
        testAutoUpdateDisabledAndOutsideModsSkipped();
        testPublicUnauthenticatedEndToEndAndLegacyMigration();
        testRateLimit403FallbackToRaw();
        testLiveFileLockedBracketPathEndToEndSwap();

        System.out.println("SelfUpdaterTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void runLockHolder(String filePath, long holdMs) throws Exception {
        Path target = new File(filePath).toPath();
        try (FileChannel channel = FileChannel.open(target, StandardOpenOption.READ, StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            long pid = SelfUpdater.getCurrentPid();
            System.out.println("LOCKED:" + pid);
            System.out.flush();
            Thread.sleep(holdMs);
            if (lock != null && lock.isValid()) {
                lock.release();
            }
        }
    }

    private static void testStrictSecurityValidation() {
        String validSha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

        assertTrue("S01 Valid artifact accepted",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        validSha,
                        25000L
                ) != null);

        assertTrue("S02 Path traversal filename rejected",
                SelfUpdater.validateArtifact(
                        "../PKR-edition-1.0.3.jar",
                        "client/client-mods/../PKR-edition-1.0.3.jar",
                        "mods/../PKR-edition-1.0.3.jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S03 Shell metacharacter filename rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar;calc",
                        "client/client-mods/PKR-edition-1.0.3.jar;calc",
                        "mods/PKR-edition-1.0.3.jar;calc",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S04 Spaces/quotes in filename rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3 \"bad\".jar",
                        "client/client-mods/PKR-edition-1.0.3 \"bad\".jar",
                        "mods/PKR-edition-1.0.3 \"bad\".jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S05 Non-PKR filename rejected",
                SelfUpdater.validateArtifact(
                        "OtherMod-1.0.3.jar",
                        "client/client-mods/OtherMod-1.0.3.jar",
                        "mods/OtherMod-1.0.3.jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S06 repoPath outside client/client-mods/ rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "server/mods/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S07 repoPath with .. rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/../evil/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S08 targetPath outside mods/ rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/PKR-edition-1.0.3.jar",
                        "config/PKR-edition-1.0.3.jar",
                        validSha,
                        25000L
                ) == null);

        assertTrue("S09 Short/non-hex SHA-256 rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        "zzzz1234",
                        25000L
                ) == null);

        assertTrue("S10 Size <= 0 or > 20 MB rejected",
                SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        validSha,
                        0L
                ) == null
                        && SelfUpdater.validateArtifact(
                        "PKR-edition-1.0.3.jar",
                        "client/client-mods/PKR-edition-1.0.3.jar",
                        "mods/PKR-edition-1.0.3.jar",
                        validSha,
                        20_000_001L
                ) == null);
    }

    private static void testRedirectDowngradeAndAuthStripping() throws Exception {
        java.net.URI httpsOrigin = java.net.URI.create("https://api.github.com/repos/a/b/contents/x");
        java.net.URI httpsSameExplicitPort = java.net.URI.create("https://api.github.com:443/other");
        java.net.URI httpsDiffPort = java.net.URI.create("https://api.github.com:8443/other");
        java.net.URI httpSameHostDowngrade = java.net.URI.create("http://api.github.com/repos/a/b/contents/x");
        java.net.URI httpsOtherHost = java.net.URI.create("https://objects.githubusercontent.com/blob/123");
        java.net.URI httpOtherHost = java.net.URI.create("http://evil.example/blob/123");

        assertTrue("S14a HTTPS->HTTP same-host downgrade redirect MUST be rejected",
                !SelfUpdater.isAllowedRedirectTarget(httpsOrigin, httpSameHostDowngrade));
        assertTrue("S14b HTTPS->HTTP cross-host downgrade redirect MUST be rejected",
                !SelfUpdater.isAllowedRedirectTarget(httpsOrigin, httpOtherHost));
        assertTrue("S14c HTTPS->HTTPS redirect allowed",
                SelfUpdater.isAllowedRedirectTarget(httpsOrigin, httpsOtherHost));
        assertTrue("S14d isSameOrigin honors scheme + host + effective port",
                SelfUpdater.isSameOrigin(httpsOrigin, httpsSameExplicitPort)
                        && !SelfUpdater.isSameOrigin(httpsOrigin, httpsDiffPort)
                        && !SelfUpdater.isSameOrigin(httpsOrigin, httpSameHostDowngrade)
                        && !SelfUpdater.isSameOrigin(httpsOrigin, httpsOtherHost));

        // Live redirect test: Server A (port P1, requires Bearer token) -> 302 to Server B (port P2, different origin -> MUST NOT receive Authorization header!)
        Path root = Files.createTempDirectory("pkr-redirect-auth-test");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.2", true));

        byte[] newJarBytes = createMockModJarBytes("1.0.3", true);
        String newSha = sha256Hex(newJarBytes);
        String manifest = buildVersionJson("1.0.3", "PKR-edition-1.0.3.jar", newJarBytes.length, newSha);
        String secretToken = "test_tok_secret_must_never_leak_on_redirect";

        try (MockGitHubServer originServer = new MockGitHubServer("Bearer " + secretToken);
             MockGitHubServer cdnServer = new MockGitHubServer(null)) {
            cdnServer.addRoute("/blob/PKR-edition-1.0.3.jar", newJarBytes);
            originServer.addRoute("/repos/MrGladHubMan/HaiTy1122-modpack/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            originServer.addRedirect("/repos/MrGladHubMan/HaiTy1122-modpack/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main",
                    cdnServer.baseUrl() + "/blob/PKR-edition-1.0.3.jar");

            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    originServer.baseUrl(),
                    "MrGladHubMan/HaiTy1122-modpack",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    secretToken,
                    true
            );
            assertTrue("S14e Redirected JAR download succeeded and verified SHA-256",
                    outcome != null && outcome.stagedUpdate != null);
            assertTrue("S14f Authorization header was STRIPPED on cross-origin redirect",
                    cdnServer.getLastAuthHeader() == null && cdnServer.getHits("/blob/PKR-edition-1.0.3.jar") == 1);
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testVersionArtifactMismatchFallsBackToNotifyOnly() throws Exception {
        Path root = Files.createTempDirectory("pkr-mismatch-test");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        byte[] oldBytes = createMockModJarBytes("1.0.2", true);
        Files.write(oldJar, oldBytes);

        // Manifest says pkrEditionVersion=1.0.3, but requiredMods still lists PKR-edition-1.0.2.jar!
        String mismatchedManifest = buildVersionJson("1.0.3", "PKR-edition-1.0.2.jar", oldBytes.length, sha256Hex(oldBytes));
        SelfUpdater.ManifestResult parsedMismatch = SelfUpdater.parseAndValidateManifest(mismatchedManifest, "1.0.2");
        assertTrue("S15a Mismatched remoteVersion (1.0.3) vs filename (1.0.2) sets artifact=null",
                parsedMismatch != null && parsedMismatch.newer && parsedMismatch.artifact == null);

        // Leading 'v' in pkrEditionVersion ("v1.0.3") matching PKR-edition-1.0.3.jar IS accepted
        byte[] v3Bytes = createMockModJarBytes("1.0.3", true);
        String vPrefixedManifest = buildVersionJson("v1.0.3", "PKR-edition-1.0.3.jar", v3Bytes.length, sha256Hex(v3Bytes));
        SelfUpdater.ManifestResult parsedV = SelfUpdater.parseAndValidateManifest(vPrefixedManifest, "1.0.2");
        assertTrue("S15b v-prefixed remoteVersion (v1.0.3) matches PKR-edition-1.0.3.jar",
                parsedV != null && parsedV.newer && parsedV.artifact != null);

        try (MockGitHubServer server = new MockGitHubServer(null)) {
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main",
                    mismatchedManifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.2.jar?ref=main",
                    oldBytes);

            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    null,
                    true
            );
            assertTrue("S15c Mismatched manifest falls back to notify-only with 0 JAR downloads",
                    outcome != null && "1.0.3".equals(outcome.remoteVersion) && outcome.stagedUpdate == null
                            && server.getHits("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.2.jar?ref=main") == 0);
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testBadShaRejectedAndPartCleaned() throws Exception {
        Path root = Files.createTempDirectory("pkr-badsha-test");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.2", true));

        byte[] newJarBytes = createMockModJarBytes("1.0.3", true);
        String wrongSha = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff";
        String manifest = buildVersionJson("1.0.3", "PKR-edition-1.0.3.jar", newJarBytes.length, wrongSha);

        try (MockGitHubServer server = new MockGitHubServer(null)) {
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main",
                    newJarBytes);

            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    null,
                    true
            );

            assertTrue("S11a Bad SHA returns notify-only outcome (stagedUpdate == null)",
                    outcome != null && "1.0.3".equals(outcome.remoteVersion) && outcome.stagedUpdate == null);

            Path updatesDir = instanceDir.resolve("config").resolve("pkredition-updates");
            assertTrue("S11b No .part or corrupt staged JAR left behind on bad SHA",
                    !Files.exists(updatesDir.resolve("PKR-edition-1.0.3.jar.part"))
                            && !Files.exists(updatesDir.resolve("PKR-edition-1.0.3.jar")));
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testInvalidZipMissingModsTomlRejected() throws Exception {
        Path root = Files.createTempDirectory("pkr-badzip-test");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.2", true));

        // Valid ZIP magic, valid matching SHA-256, but missing META-INF/mods.toml
        byte[] badZipBytes = createMockModJarBytes("1.0.3", false);
        String matchingSha = sha256Hex(badZipBytes);
        String manifest = buildVersionJson("1.0.3", "PKR-edition-1.0.3.jar", badZipBytes.length, matchingSha);

        try (MockGitHubServer server = new MockGitHubServer(null)) {
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main",
                    badZipBytes);

            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    null,
                    true
            );

            assertTrue("S12 ZIP missing META-INF/mods.toml is rejected even when SHA matches",
                    outcome != null && outcome.stagedUpdate == null);
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testAutoUpdateDisabledAndOutsideModsSkipped() throws Exception {
        Path root = Files.createTempDirectory("pkr-optout-test");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.2", true));

        Path outsideJar = root.resolve("PKR-edition-1.0.2.jar");
        Files.write(outsideJar, createMockModJarBytes("1.0.2", true));

        byte[] newJarBytes = createMockModJarBytes("1.0.3", true);
        String newSha = sha256Hex(newJarBytes);
        String manifest = buildVersionJson("1.0.3", "PKR-edition-1.0.3.jar", newJarBytes.length, newSha);

        try (MockGitHubServer server = new MockGitHubServer(null)) {
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main",
                    newJarBytes);

            SelfUpdater.CheckOutcome optOut = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    null,
                    false
            );
            assertTrue("S13a autoUpdate=false returns notify-only and never downloads JAR",
                    optOut != null && "1.0.3".equals(optOut.remoteVersion) && optOut.stagedUpdate == null
                            && server.getHits("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main") == 0);

            assertTrue("S13b currentJar outside <gameDir>/mods is rejected",
                    SelfUpdater.validateCurrentJarInMods(instanceDir, outsideJar) == null);
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testPublicUnauthenticatedEndToEndAndLegacyMigration() throws Exception {
        assertTrue("S17a Legacy HaiTy1122-modpack + null token migrates to MrGladHubMan/PKR-edition",
                "MrGladHubMan/PKR-edition".equals(SelfUpdater.resolveEffectiveRepo("MrGladHubMan/HaiTy1122-modpack", null)));
        assertTrue("S17b Legacy HaiTy1122-modpack + blank token migrates to MrGladHubMan/PKR-edition",
                "MrGladHubMan/PKR-edition".equals(SelfUpdater.resolveEffectiveRepo("MrGladHubMan/HaiTy1122-modpack", "  ")));
        assertTrue("S17c Legacy HaiTy1122-modpack + token keeps configured private repo",
                "MrGladHubMan/HaiTy1122-modpack".equals(SelfUpdater.resolveEffectiveRepo("MrGladHubMan/HaiTy1122-modpack", "test_tok_tok")));
        assertTrue("S17d Custom repo preserved without token",
                "OtherUser/CustomRepo".equals(SelfUpdater.resolveEffectiveRepo("OtherUser/CustomRepo", null)));

        Path root = Files.createTempDirectory("pkr-public-e2e");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.3.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.3", true));

        byte[] newJarBytes = createMockModJarBytes("1.0.4", true);
        String newSha = sha256Hex(newJarBytes);
        String manifest = buildVersionJson("1.0.4", "PKR-edition-1.0.4.jar", newJarBytes.length, newSha);

        try (MockGitHubServer server = new MockGitHubServer(null)) {
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.4.jar?ref=main",
                    newJarBytes);

            // Simulate an upgraded user whose old config still points at HaiTy1122-modpack with NO token
            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/HaiTy1122-modpack",
                    "main",
                    "1.0.3",
                    instanceDir,
                    oldJar,
                    null,
                    true
            );

            assertTrue("S16a Public unauthenticated download + legacy repo migration staged cleanly",
                    outcome != null && outcome.stagedUpdate != null);
            assertTrue("S16b Zero Authorization header sent in public unauthenticated mode",
                    !server.sawAnyAuthHeader());

            boolean applied = SelfUpdater.applyUpdateDirect(outcome.stagedUpdate);
            Path targetJar = modsDir.resolve("PKR-edition-1.0.4.jar");
            assertTrue("S16c Public update applied cleanly with exact SHA-256 and old JAR removed",
                    applied && !Files.exists(oldJar) && Files.isRegularFile(targetJar)
                            && newSha.equalsIgnoreCase(SelfUpdater.computeSha256(targetJar)));
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testRateLimit403FallbackToRaw() throws Exception {
        Path root = Files.createTempDirectory("pkr-403-fallback");
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Files.createDirectories(modsDir);
        Path oldJar = modsDir.resolve("PKR-edition-1.0.3.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.3", true));

        byte[] newJarBytes = createMockModJarBytes("1.0.4", true);
        String newSha = sha256Hex(newJarBytes);
        String manifest = buildVersionJson("1.0.4", "PKR-edition-1.0.4.jar", newJarBytes.length, newSha);

        try (MockGitHubServer rateLimitedApi = new MockGitHubServer(null);
             MockGitHubServer rawServer = new MockGitHubServer(null)) {
            rateLimitedApi.addStatus("/repos/MrGladHubMan/PKR-edition/contents/version.json?ref=main", "403 Forbidden");
            rateLimitedApi.addStatus("/repos/MrGladHubMan/PKR-edition/contents/client/client-mods/PKR-edition-1.0.4.jar?ref=main", "403 Forbidden");

            rawServer.addRoute("/MrGladHubMan/PKR-edition/main/version.json",
                    manifest.getBytes(StandardCharsets.UTF_8));
            rawServer.addRoute("/MrGladHubMan/PKR-edition/main/client/client-mods/PKR-edition-1.0.4.jar",
                    newJarBytes);

            SelfUpdater.CheckOutcome publicFallback = SelfUpdater.checkAndStage(
                    rateLimitedApi.baseUrl(),
                    rawServer.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.3",
                    instanceDir,
                    oldJar,
                    null,
                    true
            );
            assertTrue("S18a HTTP 403 in public mode falls back to raw endpoint and verifies SHA-256",
                    publicFallback != null && publicFallback.stagedUpdate != null
                            && rawServer.getHits("/MrGladHubMan/PKR-edition/main/version.json") == 1
                            && rawServer.getHits("/MrGladHubMan/PKR-edition/main/client/client-mods/PKR-edition-1.0.4.jar") == 1);
            assertTrue("S18b Raw fallback sends zero Authorization header",
                    !rawServer.sawAnyAuthHeader());

            // With an explicit token (private repo), HTTP 403 must NOT fall back to public raw endpoint
            int rawHitsBefore = rawServer.getHits("/MrGladHubMan/PKR-edition/main/version.json");
            SelfUpdater.CheckOutcome private403 = SelfUpdater.checkAndStage(
                    rateLimitedApi.baseUrl(),
                    rawServer.baseUrl(),
                    "MrGladHubMan/PKR-edition",
                    "main",
                    "1.0.3",
                    instanceDir,
                    oldJar,
                    "test_tok_private_token",
                    true
            );
            assertTrue("S18c Authenticated HTTP 403 does NOT fall back to public raw endpoint",
                    private403 == null && rawServer.getHits("/MrGladHubMan/PKR-edition/main/version.json") == rawHitsBefore);
        } finally {
            deleteRecursive(root);
        }
    }

    private static void testLiveFileLockedBracketPathEndToEndSwap() throws Exception {
        Path root = Files.createTempDirectory("pkr-e2e-live");
        // Deliberately include spaces AND square brackets just like CurseForge's "All in One [Modded One Block]"!
        Path instanceDir = root.resolve("All in One [Modded One Block]");
        Path modsDir = instanceDir.resolve("mods");
        Path configDir = instanceDir.resolve("config");
        Files.createDirectories(modsDir);
        Files.createDirectories(configDir);

        String expectedToken = "test_tok_test_private_token_e2e_only";
        Files.write(configDir.resolve("pkredition_token.txt"),
                ("# private token\n" + expectedToken + "\n").getBytes(StandardCharsets.UTF_8));

        Path oldJar = modsDir.resolve("PKR-edition-1.0.2.jar");
        Files.write(oldJar, createMockModJarBytes("1.0.2", true));

        // Also plant an extra stale PKR-edition-1.0.0.jar to prove zero-duplicate cleanup!
        Path staleJar = modsDir.resolve("PKR-edition-1.0.0.jar");
        Files.write(staleJar, createMockModJarBytes("1.0.0", true));

        // Plant an unrelated mod JAR to prove we NEVER touch other mods!
        Path otherMod = modsDir.resolve("jei-1.16.5-7.8.0.jar");
        Files.write(otherMod, "unrelated-mod".getBytes(StandardCharsets.UTF_8));

        byte[] newJarBytes = createMockModJarBytes("1.0.3", true);
        String newSha = sha256Hex(newJarBytes);
        String manifest = buildVersionJson("1.0.3", "PKR-edition-1.0.3.jar", newJarBytes.length, newSha);

        Process lockProcess = null;
        try (MockGitHubServer server = new MockGitHubServer("Bearer " + expectedToken)) {
            server.addRoute("/repos/MrGladHubMan/HaiTy1122-modpack/contents/version.json?ref=main",
                    manifest.getBytes(StandardCharsets.UTF_8));
            server.addRoute("/repos/MrGladHubMan/HaiTy1122-modpack/contents/client/client-mods/PKR-edition-1.0.3.jar?ref=main",
                    newJarBytes);

            // Spawn a REAL child JVM that holds an active OS file lock on PKR-edition-1.0.2.jar for 1.2s
            String javaExe = System.getProperty("java.home") + File.separator + "bin" + File.separator
                    + (SelfUpdater.isWindows() ? "java.exe" : "java");
            String cp = System.getProperty("java.class.path");
            ProcessBuilder lockPb = new ProcessBuilder(
                    javaExe, "-cp", cp, SelfUpdaterTest.class.getName(),
                    "--hold-lock", oldJar.toAbsolutePath().toString(), "1200"
            );
            lockPb.redirectErrorStream(true);
            lockProcess = lockPb.start();

            long childPid = -1L;
            try (BufferedReader br = new BufferedReader(new InputStreamReader(lockProcess.getInputStream(), StandardCharsets.UTF_8))) {
                String line = br.readLine();
                if (line != null && line.startsWith("LOCKED:")) {
                    childPid = Long.parseLong(line.substring("LOCKED:".length()).trim());
                }
            }
            assertTrue("E2E-01 Live child JVM locked PKR-edition-1.0.2.jar with PID=" + childPid, childPid > 0);

            // While child process STILL locks oldJar, run checkAndStage against mock GitHub API!
            String token = UpdateChecker.readToken(instanceDir, null, null);
            SelfUpdater.CheckOutcome outcome = SelfUpdater.checkAndStage(
                    server.baseUrl(),
                    "MrGladHubMan/HaiTy1122-modpack",
                    "main",
                    "1.0.2",
                    instanceDir,
                    oldJar,
                    token,
                    true
            );

            assertTrue("E2E-02 Download + SHA-256 + ZIP + mods.toml staged outside mods/",
                    outcome != null
                            && outcome.stagedUpdate != null
                            && Files.isRegularFile(outcome.stagedUpdate.stagedJar)
                            && !outcome.stagedUpdate.stagedJar.getParent().equals(modsDir));

            Path targetJar = modsDir.resolve("PKR-edition-1.0.3.jar");
            assertTrue("E2E-03 New JAR NOT placed in mods/ while Minecraft is still running",
                    !Files.exists(targetJar));

            // Launch the REAL detached Windows apply-update.ps1 helper targeting the live locking child PID!
            if (SelfUpdater.isWindows()) {
                SelfUpdater.launchWindowsApplyHelper(outcome.stagedUpdate, childPid);
            } else {
                lockProcess.waitFor();
                SelfUpdater.applyUpdateDirect(outcome.stagedUpdate);
            }

            // Wait for child lock holder to finish and for apply-update.ps1 to complete the swap
            lockProcess.waitFor();
            Path logFile = outcome.stagedUpdate.logFile;
            Path scriptFile = outcome.stagedUpdate.stagingDir.resolve("apply-update.ps1");

            long deadline = System.currentTimeMillis() + 15000L;
            while (System.currentTimeMillis() < deadline) {
                if (Files.isRegularFile(targetJar)
                        && !Files.exists(oldJar)
                        && Files.isRegularFile(logFile)
                        && !Files.exists(scriptFile)) {
                    break;
                }
                Thread.sleep(150L);
            }

            assertTrue("E2E-04 Old PKR-edition-1.0.2.jar deleted after PID exit", !Files.exists(oldJar));
            assertTrue("E2E-05 Stale PKR-edition-1.0.0.jar cleaned up (0 duplicates)", !Files.exists(staleJar));
            assertTrue("E2E-06 New PKR-edition-1.0.3.jar installed in bracketed mods/ dir", Files.isRegularFile(targetJar));
            assertTrue("E2E-07 Installed PKR-edition-1.0.3.jar SHA-256 matches exact expected hash",
                    Files.isRegularFile(targetJar) && newSha.equalsIgnoreCase(SelfUpdater.computeSha256(targetJar)));

            // Count all PKR-edition-*.jar in mods/ -> MUST be strictly 1!
            List<String> pkrJars = new ArrayList<>();
            File[] modFiles = modsDir.toFile().listFiles();
            if (modFiles != null) {
                for (File f : modFiles) {
                    if (f.getName().startsWith("PKR-edition-") && f.getName().endsWith(".jar")) {
                        pkrJars.add(f.getName());
                    }
                }
            }
            assertTrue("E2E-08 Strictly 1 PKR-edition JAR in mods/ (found: " + pkrJars + ")",
                    pkrJars.size() == 1 && "PKR-edition-1.0.3.jar".equals(pkrJars.get(0)));
            assertTrue("E2E-09 Unrelated mod JAR (jei) completely untouched", Files.isRegularFile(otherMod));
            assertTrue("E2E-10 Staged JAR cleaned up", !Files.exists(outcome.stagedUpdate.stagedJar));
            assertTrue("E2E-11 apply-update.ps1 self-deleted", !Files.exists(scriptFile));

            String logText = Files.isRegularFile(logFile)
                    ? new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8)
                    : "";
            assertTrue("E2E-12 last-update.log records SUCCESS with verified SHA-256",
                    logText.contains("SUCCESS:") && logText.contains("PKR-edition-1.0.3.jar") && logText.contains(newSha));
        } finally {
            if (lockProcess != null && lockProcess.isAlive()) {
                lockProcess.destroyForcibly();
            }
            deleteRecursive(root);
        }
    }

    private static byte[] createMockModJarBytes(String version, boolean includeModsToml) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            if (includeModsToml) {
                zos.putNextEntry(new ZipEntry("META-INF/mods.toml"));
                String toml = "modLoader=\"javafml\"\n[[mods]]\nmodId=\"pkredition\"\nversion=\"" + version + "\"\n";
                zos.write(toml.getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
            zos.putNextEntry(new ZipEntry("pack.mcmeta"));
            zos.write("{\"pack\":{\"pack_format\":6}}".getBytes(StandardCharsets.UTF_8));
            zos.closeEntry();
        }
        return baos.toByteArray();
    }

    private static String buildVersionJson(String version, String jarName, long size, String sha256) {
        return "{\n"
                + "  \"version\": \"1.1.2\",\n"
                + "  \"pkrEditionVersion\": \"" + version + "\",\n"
                + "  \"client\": {\n"
                + "    \"requiredMods\": [\n"
                + "      {\n"
                + "        \"name\": \"" + jarName + "\",\n"
                + "        \"repoPath\": \"client/client-mods/" + jarName + "\",\n"
                + "        \"targetPath\": \"mods/" + jarName + "\",\n"
                + "        \"size\": " + size + ",\n"
                + "        \"sha256\": \"" + sha256 + "\",\n"
                + "        \"clientOnly\": true\n"
                + "      }\n"
                + "    ]\n"
                + "  }\n"
                + "}\n";
    }

    private static String sha256Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] hash = md.digest(data);
        char[] hex = "0123456789abcdef".toCharArray();
        char[] out = new char[hash.length * 2];
        for (int i = 0; i < hash.length; i++) {
            int v = hash[i] & 0xFF;
            out[i * 2] = hex[v >>> 4];
            out[i * 2 + 1] = hex[v & 0x0F];
        }
        return new String(out);
    }

    private static void deleteRecursive(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        File file = path.toFile();
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child.toPath());
                }
            }
        }
        file.delete();
    }

    private static void assertTrue(String name, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.err.println("[FAIL] " + name);
        }
    }

    // Minimal HTTP/1.1 mock server using plain ServerSocket so it runs on both JDK 17 and JRE 1.8.0_51
    private static final class MockGitHubServer implements AutoCloseable {
        private final ServerSocket socket;
        private final String requiredAuthHeader;
        private final Map<String, byte[]> routes = new HashMap<>();
        private final Map<String, String> redirects = new HashMap<>();
        private final Map<String, String> customStatuses = new HashMap<>();
        private final Map<String, AtomicInteger> hits = new HashMap<>();
        private final Thread acceptThread;
        private volatile boolean running = true;
        private volatile String lastAuthHeader = null;
        private volatile boolean sawAnyAuth = false;

        MockGitHubServer(String requiredAuthHeader) throws IOException {
            this.requiredAuthHeader = requiredAuthHeader;
            this.socket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            this.acceptThread = new Thread(this::serveLoop, "MockGitHubServer");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        void addRoute(String pathAndQuery, byte[] body) {
            routes.put(pathAndQuery, body);
            hits.put(pathAndQuery, new AtomicInteger(0));
        }

        void addRedirect(String pathAndQuery, String locationUrl) {
            redirects.put(pathAndQuery, locationUrl);
            hits.put(pathAndQuery, new AtomicInteger(0));
        }

        void addStatus(String pathAndQuery, String statusLine) {
            customStatuses.put(pathAndQuery, statusLine);
            hits.put(pathAndQuery, new AtomicInteger(0));
        }

        String getLastAuthHeader() {
            return lastAuthHeader;
        }

        boolean sawAnyAuthHeader() {
            return sawAnyAuth;
        }

        int getHits(String pathAndQuery) {
            AtomicInteger c = hits.get(pathAndQuery);
            return c != null ? c.get() : 0;
        }

        String baseUrl() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        private void serveLoop() {
            while (running) {
                try (Socket client = socket.accept()) {
                    handleClient(client);
                } catch (IOException ignored) {
                    if (!running) {
                        break;
                    }
                }
            }
        }

        private void handleClient(Socket client) throws IOException {
            client.setSoTimeout(3000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ");
            String target = parts.length >= 2 ? parts[1] : "/";

            String authHeader = null;
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim();
                    String v = line.substring(colon + 1).trim();
                    if ("Authorization".equalsIgnoreCase(k)) {
                        authHeader = v;
                        sawAnyAuth = true;
                    }
                }
            }
            lastAuthHeader = authHeader;

            OutputStream out = client.getOutputStream();
            if (requiredAuthHeader != null && !requiredAuthHeader.equals(authHeader)) {
                byte[] body = "Unauthorized".getBytes(StandardCharsets.UTF_8);
                writeResponse(out, "401 Unauthorized", body);
                return;
            }

            String customStatus = customStatuses.get(target);
            if (customStatus != null) {
                AtomicInteger counter = hits.get(target);
                if (counter != null) {
                    counter.incrementAndGet();
                }
                writeResponse(out, customStatus, customStatus.getBytes(StandardCharsets.UTF_8));
                return;
            }

            String redirectTo = redirects.get(target);
            if (redirectTo != null) {
                AtomicInteger counter = hits.get(target);
                if (counter != null) {
                    counter.incrementAndGet();
                }
                String header = "HTTP/1.1 302 Found\r\n"
                        + "Location: " + redirectTo + "\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(header.getBytes(StandardCharsets.US_ASCII));
                out.flush();
                return;
            }

            byte[] payload = routes.get(target);
            if (payload == null) {
                byte[] body = "Not Found".getBytes(StandardCharsets.UTF_8);
                writeResponse(out, "404 Not Found", body);
                return;
            }

            AtomicInteger counter = hits.get(target);
            if (counter != null) {
                counter.incrementAndGet();
            }
            writeResponse(out, "200 OK", payload);
        }

        private static void writeResponse(OutputStream out, String status, byte[] body) throws IOException {
            String header = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: application/octet-stream\r\n"
                    + "Content-Length: " + body.length + "\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(header.getBytes(StandardCharsets.US_ASCII));
            out.write(body);
            out.flush();
        }

        @Override
        public void close() throws IOException {
            running = false;
            socket.close();
        }
    }
}
