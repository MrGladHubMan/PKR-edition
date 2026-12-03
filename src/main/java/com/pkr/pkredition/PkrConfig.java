package com.pkr.pkredition;

import net.minecraftforge.common.ForgeConfigSpec;

public final class PkrConfig {
    public static final String DEFAULT_PUBLIC_REPO = "MrGladHubMan/PKR-edition";
    public static final String LEGACY_PRIVATE_REPO = "MrGladHubMan/HaiTy1122-modpack";

    public static final ForgeConfigSpec CLIENT_SPEC;

    public static final ForgeConfigSpec.BooleanValue ENABLED;
    public static final ForgeConfigSpec.BooleanValue PROTECT_LOW_DURABILITY;
    public static final ForgeConfigSpec.IntValue MIN_DURABILITY;
    public static final ForgeConfigSpec.BooleanValue SKIP_INSTANT_BREAK;
    public static final ForgeConfigSpec.BooleanValue PLAY_TOGGLE_SOUND;
    public static final ForgeConfigSpec.BooleanValue ENABLE_UPDATE_CHECK;
    public static final ForgeConfigSpec.BooleanValue AUTO_UPDATE;
    public static final ForgeConfigSpec.ConfigValue<String> GITHUB_REPO;
    public static final ForgeConfigSpec.ConfigValue<String> GITHUB_BRANCH;

    private static volatile boolean fallbackEnabled = true;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.push("general");
        ENABLED = builder
                .comment("Enable auto tool swap.")
                .define("enabled", true);
        PROTECT_LOW_DURABILITY = builder
                .comment("Skip tools at or below minDurability instead of letting them break.")
                .define("protectLowDurability", false);
        MIN_DURABILITY = builder
                .comment("Remaining durability threshold when protectLowDurability is true.")
                .defineInRange("minDurability", 0, 0, 1000);
        SKIP_INSTANT_BREAK = builder
                .comment("Don't swap on instant-break blocks (torches, flowers, grass, etc.).")
                .define("skipInstantBreak", true);
        PLAY_TOGGLE_SOUND = builder
                .comment("Play UI click sound when toggling auto swap.")
                .define("playToggleSound", true);
        builder.pop();

        builder.push("update");
        ENABLE_UPDATE_CHECK = builder
                .comment("Check GitHub for newer PKR edition releases on startup.")
                .define("enableUpdateCheck", true);
        AUTO_UPDATE = builder
                .comment("Download verified updates and apply them automatically when Minecraft closes.")
                .define("autoUpdate", true);
        GITHUB_REPO = builder
                .comment("GitHub repository (owner/repo) hosting version.json.")
                .define("githubRepo", DEFAULT_PUBLIC_REPO);
        GITHUB_BRANCH = builder
                .comment("Branch to fetch version.json from.")
                .define("githubBranch", "main");
        builder.pop();

        CLIENT_SPEC = builder.build();
    }

    private PkrConfig() {
    }

    public static boolean isEnabled() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                boolean val = ENABLED.get();
                fallbackEnabled = val;
                return val;
            } catch (RuntimeException ignored) {
                return fallbackEnabled;
            }
        }
        return fallbackEnabled;
    }

    public static boolean toggleEnabled() {
        boolean next = !isEnabled();
        setEnabled(next);
        return next;
    }

    public static void setEnabled(boolean enabled) {
        fallbackEnabled = enabled;
        if (CLIENT_SPEC.isLoaded()) {
            try {
                ENABLED.set(enabled);
                ENABLED.save();
            } catch (RuntimeException ex) {
                PkrEditionMod.LOGGER.debug("Failed to save pkredition-client.toml: {}", ex.getMessage());
            }
        }
    }

    public static boolean protectLowDurability() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return PROTECT_LOW_DURABILITY.get();
            } catch (RuntimeException ignored) {
                return false;
            }
        }
        return false;
    }

    public static int getMinDurability() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return MIN_DURABILITY.get();
            } catch (RuntimeException ignored) {
                return 0;
            }
        }
        return 0;
    }

    public static boolean skipInstantBreak() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return SKIP_INSTANT_BREAK.get();
            } catch (RuntimeException ignored) {
                return true;
            }
        }
        return true;
    }

    public static boolean playToggleSound() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return PLAY_TOGGLE_SOUND.get();
            } catch (RuntimeException ignored) {
                return true;
            }
        }
        return true;
    }

    public static boolean isUpdateCheckEnabled() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return ENABLE_UPDATE_CHECK.get();
            } catch (RuntimeException ignored) {
                return true;
            }
        }
        return true;
    }

    public static boolean isAutoUpdateEnabled() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                return AUTO_UPDATE.get();
            } catch (RuntimeException ignored) {
                return true;
            }
        }
        return true;
    }

    public static String getGithubRepo() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                String value = GITHUB_REPO.get();
                if (value != null && !value.trim().isEmpty()) {
                    return value.trim();
                }
            } catch (RuntimeException ignored) {
            }
        }
        return DEFAULT_PUBLIC_REPO;
    }

    public static String getGithubBranch() {
        if (CLIENT_SPEC.isLoaded()) {
            try {
                String value = GITHUB_BRANCH.get();
                if (value != null && !value.trim().isEmpty()) {
                    return value.trim();
                }
            } catch (RuntimeException ignored) {
            }
        }
        return "main";
    }
}
