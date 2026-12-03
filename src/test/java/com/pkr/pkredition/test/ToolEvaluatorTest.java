package com.pkr.pkredition.test;

import com.pkr.pkredition.ToolCandidate;
import com.pkr.pkredition.ToolEvaluator;
import com.pkr.pkredition.UpdateChecker;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ToolEvaluatorTest {
    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        testPickaxeOnStone();
        testAxeOnWood();
        testShovelOnDirt();
        testShearsOnLeaves();
        testHoeOnHayBale();
        testSwordOnCobweb();
        testEfficiencyFormulaExact();
        testEfficiencyIronBeatsPlainDiamond();
        testObsidianHarvestTierBeatsFasterGold();
        testDiamondOreHarvestTierBeatsFasterGold();
        testBrokenTinkersSkipped();
        testBrokenSilentGearSkippedEvenWithMinDurabilityZero();
        testDefaultAllowToolToBreakAtOneDurability();
        testLowDurabilityToolProtectedWhenOptInEnabled();
        testUnbreakableToolNeverSkipped();
        testUnchargedMekanismAndEnergyToolsSkipped();
        testChargedAtomicDisassemblerBeatsDiamondPickaxe();
        testSmoothnessExactSpeedTieKeepsCurrentSlot();
        testSmoothnessNoBetterToolOnGlassKeepsCurrentSlot();
        testSmoothnessNoPickaxeOnStoneKeepsCurrentSlot();
        testSmoothnessCurrentSlotLowDurabilityReplacementAndFallback();
        testBlockSkipRulesAirBedrockInstantBreak();
        testUpdateCheckerJsonSemverAndTokens();

        System.out.println("ToolEvaluatorTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static ToolCandidate[] emptyHotbar(boolean requiresTool) {
        ToolCandidate[] hb = new ToolCandidate[9];
        for (int i = 0; i < 9; i++) {
            hb[i] = ToolCandidate.emptyHand(i, requiresTool);
        }
        return hb;
    }

    private static ToolCandidate usableTool(int slot, boolean canHarvest, float baseSpeed, int eff) {
        float effSpeed = ToolEvaluator.computeEffectiveSpeed(baseSpeed, eff);
        return new ToolCandidate(slot, false, true, canHarvest, baseSpeed, effSpeed);
    }

    private static ToolCandidate unusableTool(int slot, float baseSpeed) {
        return new ToolCandidate(slot, false, false, false, baseSpeed, baseSpeed);
    }

    // 1. Pickaxe vs Axe vs Shovel vs Sword vs Shears on Stone (requiresTool=true)
    private static void testPickaxeOnStone() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, false, 1.0f, 0); // Sword
        hb[1] = usableTool(1, false, 1.0f, 0); // Axe
        hb[2] = usableTool(2, false, 1.0f, 0); // Shovel
        hb[3] = usableTool(3, true, 8.0f, 0);  // Diamond Pickaxe
        hb[4] = usableTool(4, false, 1.0f, 0); // Shears
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T01 Pickaxe on Stone", 3, chosen);
    }

    // 2. Axe on Oak Log (requiresTool=false)
    private static void testAxeOnWood() {
        ToolCandidate[] hb = emptyHotbar(false);
        hb[0] = usableTool(0, true, 1.0f, 0); // Pickaxe
        hb[1] = usableTool(1, true, 8.0f, 0); // Diamond Axe
        hb[2] = usableTool(2, true, 1.0f, 0); // Shovel
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, false);
        assertEquals("T02 Axe on Wood", 1, chosen);
    }

    // 3. Shovel on Dirt/Gravel (requiresTool=false)
    private static void testShovelOnDirt() {
        ToolCandidate[] hb = emptyHotbar(false);
        hb[0] = usableTool(0, true, 1.0f, 0); // Pickaxe
        hb[2] = usableTool(2, true, 6.0f, 0); // Iron Shovel
        hb[5] = usableTool(5, true, 9.0f, 0); // Netherite Shovel
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, false);
        assertEquals("T03 Fastest Shovel on Dirt", 5, chosen);
    }

    // 4. Shears vs Hoe on Leaves
    private static void testShearsOnLeaves() {
        ToolCandidate[] hb = emptyHotbar(false);
        hb[0] = usableTool(0, true, 8.0f, 0);  // Diamond Hoe
        hb[7] = usableTool(7, true, 15.0f, 0); // Shears
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, false);
        assertEquals("T04 Shears beat Hoe on Leaves", 7, chosen);
    }

    // 5. Hoe on Hay Bale / Nether Wart Block
    private static void testHoeOnHayBale() {
        ToolCandidate[] hb = emptyHotbar(false);
        hb[0] = usableTool(0, true, 1.0f, 0); // Pickaxe
        hb[4] = usableTool(4, true, 8.0f, 0); // Diamond Hoe
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, false);
        assertEquals("T05 Hoe on Hay Bale", 4, chosen);
    }

    // 6. Sword on Cobweb (requiresTool=true)
    private static void testSwordOnCobweb() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, false, 1.0f, 0); // Pickaxe
        hb[1] = usableTool(1, true, 15.0f, 0); // Sword
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T06 Sword on Cobweb", 1, chosen);
    }

    // 7. Exact PlayerEntity.getDigSpeed Efficiency formula
    private static void testEfficiencyFormulaExact() {
        assertFloatEquals("T07a Diamond Eff V = 8 + 26 = 34", 34.0f, ToolEvaluator.computeEffectiveSpeed(8.0f, 5));
        assertFloatEquals("T07b Iron Eff III = 6 + 10 = 16", 16.0f, ToolEvaluator.computeEffectiveSpeed(6.0f, 3));
        assertFloatEquals("T07c Wrong tool (1.0f) Eff V stays 1.0f", 1.0f, ToolEvaluator.computeEffectiveSpeed(1.0f, 5));
        assertFloatEquals("T07d Broken tool (0.3f) Eff V stays 0.3f", 0.3f, ToolEvaluator.computeEffectiveSpeed(0.3f, 5));
        assertFloatEquals("T07e Zero speed stays 0.0f", 0.0f, ToolEvaluator.computeEffectiveSpeed(0.0f, 5));
    }

    // 8. Efficiency V Iron Pickaxe (32.0f) beats unenchanted Diamond Pickaxe (8.0f) on Cobblestone
    private static void testEfficiencyIronBeatsPlainDiamond() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, true, 8.0f, 0); // Diamond Pickaxe = 8.0
        hb[3] = usableTool(3, true, 6.0f, 5); // Iron Pickaxe Eff V = 6 + 26 = 32.0
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T08 Efficiency V Iron beats plain Diamond on Cobble", 3, chosen);
    }

    // 9. Obsidian harvest tier: Diamond Pickaxe (canHarvest=true, 8.0f) beats Gold Eff V (canHarvest=false, 38.0f)
    private static void testObsidianHarvestTierBeatsFasterGold() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, false, 12.0f, 5); // Gold Pickaxe Eff V = 38.0, cannot harvest Obsidian
        hb[2] = usableTool(2, true, 8.0f, 0);   // Diamond Pickaxe = 8.0, CAN harvest Obsidian
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T09 Diamond Pickaxe beats Gold Eff V on Obsidian", 2, chosen);
    }

    // 10. Diamond Ore harvest tier: Iron Pickaxe (canHarvest=true) beats Gold Pickaxe (canHarvest=false)
    private static void testDiamondOreHarvestTierBeatsFasterGold() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[1] = usableTool(1, false, 12.0f, 0); // Gold Pickaxe
        hb[4] = usableTool(4, true, 6.0f, 0);   // Iron Pickaxe
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 1, true);
        assertEquals("T10 Iron Pickaxe beats Gold Pickaxe on Diamond Ore", 4, chosen);
    }

    // 11. Broken Tinkers' Construct tool (tic_broken=true, 0.3f) skipped; 1-hit-left non-broken Tinkers tool STILL usable by default!
    private static void testBrokenTinkersSkipped() {
        boolean usableBroken = ToolEvaluator.isToolUsable(
                false, 0.3f, 0.3f,
                true, false, true, false,
                500, 500, false, 0, false, false
        );
        assertTrue("T11a Tinkers tic_broken must be unusable even when protectLowDurability=false", !usableBroken);

        boolean usableLastHit = ToolEvaluator.isToolUsable(
                false, 10.0f, 10.0f,
                false, false, true, false,
                499, 500, false, 2, false, false
        );
        assertTrue("T11b Tinkers tool with 1 hit left (not tic_broken) IS usable by default to break cleanly", usableLastHit);

        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = unusableTool(0, 0.3f);        // Broken Tinkers Manyullyn Pickaxe
        hb[2] = usableTool(2, true, 6.0f, 0); // Healthy Iron Pickaxe
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T11c Skips broken Tinkers and picks healthy Iron Pickaxe", 2, chosen);
    }

    // 12. Silent Gear: remaining <= 1 is broken (GearHelper.isBroken); remaining == 2 is last usable hit and still usable!
    private static void testBrokenSilentGearSkippedEvenWithMinDurabilityZero() {
        boolean brokenAtOne = ToolEvaluator.isToolUsable(
                false, 0.25f, 0.25f,
                false, true, true, false,
                499, 500, false, 0, false, false
        );
        assertTrue("T12a Silent Gear with 1 durability remaining (GearHelper.isBroken) is skipped", !brokenAtOne);

        boolean usableLastHitAtTwo = ToolEvaluator.isToolUsable(
                false, 8.0f, 8.0f,
                false, true, true, false,
                498, 500, false, 2, false, false
        );
        assertTrue("T12b Silent Gear with 2 durability remaining (last usable hit before GearHelper.isBroken) IS usable by default", usableLastHitAtTwo);

        boolean usableHealthy = ToolEvaluator.isToolUsable(
                false, 8.0f, 8.0f,
                false, true, true, false,
                400, 500, true, 2, false, false
        );
        assertTrue("T12c Healthy Silent Gear tool is usable", usableHealthy);
    }

    // 13a. DEFAULT (v1.0.1): protectLowDurability=false -> tool with 1 durability left IS swapped to and used until it breaks!
    // Even if an upgraded 1.0.0 config still has minDurability=2!
    private static void testDefaultAllowToolToBreakAtOneDurability() {
        boolean oneDurLeftDefault = ToolEvaluator.isToolUsable(
                false, 9.0f, 9.0f,
                false, false, true, false,
                2030, 2031, false, 2, false, false // remaining = 1, legacy minDurability=2, protectLowDurability=false!
        );
        assertTrue("T13a Default protectLowDurability=false allows 1-durability tool even with legacy minDurability=2", oneDurLeftDefault);

        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, true, 6.0f, 0); // Healthy Iron Pickaxe
        hb[1] = new ToolCandidate(1, false, oneDurLeftDefault, true, 9.0f, 9.0f); // 1-durability Netherite Pickaxe
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T13b Default swaps to 1-durability Netherite Pickaxe and lets it break cleanly", 1, chosen);
    }

    // 13b. OPT-IN: protectLowDurability=true with minDurability=2 still protects low-durability tools
    private static void testLowDurabilityToolProtectedWhenOptInEnabled() {
        boolean atThreshold = ToolEvaluator.isToolUsable(
                false, 9.0f, 9.0f,
                false, false, true, false,
                2029, 2031, true, 2, false, false // remaining = 2 <= 2
        );
        boolean aboveThreshold = ToolEvaluator.isToolUsable(
                false, 9.0f, 9.0f,
                false, false, true, false,
                2028, 2031, true, 2, false, false // remaining = 3 > 2
        );
        assertTrue("T13c Opt-in protectLowDurability=true skips remaining == minDurability (2)", !atThreshold);
        assertTrue("T13d Opt-in protectLowDurability=true allows remaining == 3 (> 2)", aboveThreshold);

        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, true, 6.0f, 0);  // Healthy Iron Pickaxe
        hb[1] = unusableTool(1, 9.0f);         // Protected Netherite Pickaxe (2 dur left)
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T13e Opt-in protection does NOT swap to nearly-broken Netherite Pickaxe", 0, chosen);
    }

    // 14. Unbreakable tool (NBT Unbreakable:1b) is NEVER skipped by durability guard
    private static void testUnbreakableToolNeverSkipped() {
        boolean usable = ToolEvaluator.isToolUsable(
                false, 12.0f, 38.0f,
                false, true, true, true,
                999, 1000, true, 2, false, false
        );
        assertTrue("T14 Unbreakable tool remains usable regardless of damage/minDurability", usable);
    }

    // 15. Uncharged Mekanism Atomic Disassembler / Meka-Tool / empty FE tool skipped
    private static void testUnchargedMekanismAndEnergyToolsSkipped() {
        boolean deadDisassembler = ToolEvaluator.isToolUsable(
                false, 0.0f, 0.0f,
                false, false, false, false,
                0, 0, false, 0, true, false
        );
        boolean offModeMekaTool = ToolEvaluator.isToolUsable(
                false, 1.0f, 1.0f,
                false, false, false, false,
                0, 0, false, 0, true, false
        );
        boolean emptyFeDrill = ToolEvaluator.isToolUsable(
                false, 8.0f, 8.0f,
                false, false, false, false,
                0, 0, false, 0, true, true
        );
        assertTrue("T15a 0-speed Mekanism tool unusable", !deadDisassembler);
        assertTrue("T15b <=1.0f-speed Mekanism/energy tool unusable", !offModeMekaTool);
        assertTrue("T15c Empty FE capability tool unusable", !emptyFeDrill);

        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = unusableTool(0, 0.0f);        // Uncharged Meka-Tool
        hb[3] = usableTool(3, true, 8.0f, 0); // Diamond Pickaxe
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T15d Swaps off uncharged Meka-Tool to Diamond Pickaxe", 3, chosen);
    }

    // 16. Charged Mekanism Atomic Disassembler (20.0f) beats Diamond Pickaxe (8.0f)
    private static void testChargedAtomicDisassemblerBeatsDiamondPickaxe() {
        boolean chargedUsable = ToolEvaluator.isToolUsable(
                false, 20.0f, 20.0f,
                false, false, false, false,
                0, 0, false, 0, true, false
        );
        assertTrue("T16a Charged Atomic Disassembler is usable", chargedUsable);

        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, true, 8.0f, 0);  // Diamond Pickaxe
        hb[5] = usableTool(5, true, 20.0f, 0); // Atomic Disassembler NORMAL
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 0, true);
        assertEquals("T16b Charged Atomic Disassembler wins", 5, chosen);
    }

    // 17. SMOOTHNESS RULE: Exact speed tie MUST keep currentSlot!
    private static void testSmoothnessExactSpeedTieKeepsCurrentSlot() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[1] = usableTool(1, true, 8.0f, 0); // Diamond Pickaxe #1
        hb[6] = usableTool(6, true, 8.0f, 0); // Diamond Pickaxe #2 (exact tie!)
        int chosenFrom6 = ToolEvaluator.selectBestHotbarSlot(hb, 6, true);
        int chosenFrom1 = ToolEvaluator.selectBestHotbarSlot(hb, 1, true);
        assertEquals("T17a Exact tie keeps slot 6", 6, chosenFrom6);
        assertEquals("T17b Exact tie keeps slot 1", 1, chosenFrom1);

        // Within epsilon (8.005 vs 8.000) also keeps current slot
        hb[1] = usableTool(1, true, 8.005f, 0);
        int chosenEpsilon = ToolEvaluator.selectBestHotbarSlot(hb, 6, true);
        assertEquals("T17c Within 0.01f epsilon keeps current slot 6", 6, chosenEpsilon);
    }

    // 18. SMOOTHNESS RULE: Holding Food/Block on Glass (no better tool exists) keeps currentSlot!
    private static void testSmoothnessNoBetterToolOnGlassKeepsCurrentSlot() {
        ToolCandidate[] hb = emptyHotbar(false);
        hb[0] = usableTool(0, true, 1.0f, 0); // Diamond Pickaxe (1.0f on Glass)
        hb[1] = usableTool(1, true, 1.0f, 0); // Diamond Axe (1.0f on Glass)
        hb[2] = usableTool(2, true, 1.0f, 0); // Diamond Shovel (1.0f on Glass)
        hb[6] = usableTool(6, true, 1.0f, 0); // Cooked Beef held by player
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 6, false);
        assertEquals("T18 Holding food on Glass stays on slot 6", 6, chosen);
    }

    // 19. SMOOTHNESS RULE: Holding Torch on Stone when NO pickaxe exists in hotbar keeps currentSlot!
    private static void testSmoothnessNoPickaxeOnStoneKeepsCurrentSlot() {
        ToolCandidate[] hb = emptyHotbar(true);
        hb[0] = usableTool(0, false, 1.0f, 0); // Axe
        hb[1] = usableTool(1, false, 1.0f, 0); // Shovel
        hb[5] = usableTool(5, false, 1.0f, 0); // Torch currently held
        int chosen = ToolEvaluator.selectBestHotbarSlot(hb, 5, true);
        assertEquals("T19 No pickaxe on Stone stays smoothly on Torch slot 5", 5, chosen);
    }

    // 20. SMOOTHNESS RULE: Current slot is low-durability pickaxe -> swaps to healthy backup if present, stays if none
    private static void testSmoothnessCurrentSlotLowDurabilityReplacementAndFallback() {
        ToolCandidate[] hbWithBackup = emptyHotbar(true);
        hbWithBackup[0] = unusableTool(0, 8.0f);        // Low-durability Diamond Pickaxe held
        hbWithBackup[4] = usableTool(4, true, 6.0f, 0); // Healthy Iron Pickaxe backup
        assertEquals("T20a Swaps off low-durability Pickaxe to healthy Iron Pickaxe", 4,
                ToolEvaluator.selectBestHotbarSlot(hbWithBackup, 0, true));

        ToolCandidate[] hbNoBackup = emptyHotbar(false);
        hbNoBackup[3] = unusableTool(3, 1.0f);          // Low-durability Pickaxe held on Dirt, no shovel in hotbar
        hbNoBackup[0] = usableTool(0, true, 1.0f, 0);   // Steak
        assertEquals("T20b No helpful replacement tool -> stays smoothly on current slot 3", 3,
                ToolEvaluator.selectBestHotbarSlot(hbNoBackup, 3, false));
    }

    // 21. Air, Bedrock (-1.0f), and instant-break (0.0f) block skip rules
    private static void testBlockSkipRulesAirBedrockInstantBreak() {
        assertTrue("T21a Air always skipped", ToolEvaluator.shouldSkipBlock(true, 1.5f, true));
        assertTrue("T21b Bedrock (-1.0f) always skipped", ToolEvaluator.shouldSkipBlock(false, -1.0f, false));
        assertTrue("T21c Torch (0.0f) skipped when skipInstantBreak=true", ToolEvaluator.shouldSkipBlock(false, 0.0f, true));
        assertTrue("T21d Torch (0.0f) evaluated when skipInstantBreak=false", !ToolEvaluator.shouldSkipBlock(false, 0.0f, false));
        assertTrue("T21e Stone (1.5f) never skipped", !ToolEvaluator.shouldSkipBlock(false, 1.5f, true));
    }

    // 22. UpdateChecker JSON parsing, semver comparisons, and token loading
    private static void testUpdateCheckerJsonSemverAndTokens() throws Exception {
        String sampleJson = "{\"version\":\"1.1.0\",\"pkrEditionVersion\":\"1.0.2\"}";
        assertEquals("T22a Parse pkrEditionVersion", "1.0.2", UpdateChecker.parseRemoteVersion(sampleJson));
        assertEquals("T22b Missing field returns null", null, UpdateChecker.parseRemoteVersion("{\"version\":\"1.0.1\"}"));
        assertEquals("T22c Malformed JSON returns null", null, UpdateChecker.parseRemoteVersion("{bad json"));

        assertTrue("T22d 1.0.1 > 1.0.0", UpdateChecker.isNewerVersion("1.0.1", "1.0.0"));
        assertTrue("T22e 1.1.0 > 1.0.9", UpdateChecker.isNewerVersion("1.1.0", "1.0.9"));
        assertTrue("T22f v2.0.0 > 1.9.9", UpdateChecker.isNewerVersion("v2.0.0", "1.9.9"));
        assertTrue("T22g 1.0.0 == 1.0.0 (not newer)", !UpdateChecker.isNewerVersion("1.0.0", "1.0.0"));
        assertTrue("T22h 0.9.9 < 1.0.0 (not newer)", !UpdateChecker.isNewerVersion("0.9.9", "1.0.0"));
        assertTrue("T22i 1.0.0-beta < 1.0.0 (not newer)", !UpdateChecker.isNewerVersion("1.0.0-beta", "1.0.0"));

        // Verify token file precedence & BOM/comment handling in a temp directory:
        // config/pkredition_token.txt -> github_token.txt -> HAITY_GITHUB_TOKEN -> GITHUB_TOKEN
        Path tempDir = Files.createTempDirectory("pkr-update-test");
        try {
            Path cfgDir = tempDir.resolve("config");
            Files.createDirectories(cfgDir);
            Path cfgToken = cfgDir.resolve("pkredition_token.txt");
            Path rootToken = tempDir.resolve("github_token.txt");
            Files.write(rootToken, "  test_tok_from_root_999  \n".getBytes(StandardCharsets.UTF_8));
            Files.write(cfgToken, "# comment line\n\uFEFFtest_tok_from_config_123\n".getBytes(StandardCharsets.UTF_8));

            assertEquals("T22j config/pkredition_token.txt wins over root & env and strips BOM/comments",
                    "test_tok_from_config_123", UpdateChecker.readToken(tempDir, "test_tok_from_haity_env", "test_tok_from_gh_env"));

            Files.delete(cfgToken);
            assertEquals("T22k Root github_token.txt wins over env when config token missing",
                    "test_tok_from_root_999", UpdateChecker.readToken(tempDir, "test_tok_from_haity_env", "test_tok_from_gh_env"));

            Files.delete(rootToken);
            assertEquals("T22l HAITY_GITHUB_TOKEN wins over GITHUB_TOKEN when no files exist",
                    "test_tok_from_haity_env", UpdateChecker.readToken(tempDir, "test_tok_from_haity_env", "test_tok_from_gh_env"));

            assertEquals("T22m GITHUB_TOKEN fallback when HAITY_GITHUB_TOKEN unset",
                    "test_tok_from_gh_env", UpdateChecker.readToken(tempDir, null, "test_tok_from_gh_env"));
        } finally {
            Files.deleteIfExists(tempDir.resolve("github_token.txt"));
            Files.deleteIfExists(tempDir.resolve("config").resolve("pkredition_token.txt"));
            Files.deleteIfExists(tempDir.resolve("config"));
            Files.deleteIfExists(tempDir);
        }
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

    private static void assertEquals(String name, Object expected, Object actual) {
        boolean eq = (expected == null && actual == null) || (expected != null && expected.equals(actual));
        if (eq) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.err.println("[FAIL] " + name + " -> expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertFloatEquals(String name, float expected, float actual) {
        if (Math.abs(expected - actual) < 0.0001f) {
            passed++;
            System.out.println("[PASS] " + name);
        } else {
            failed++;
            System.err.println("[FAIL] " + name + " -> expected=" + expected + ", actual=" + actual);
        }
    }
}
