package com.pkr.pkredition;

public final class ToolEvaluator {
    public static final float SPEED_EPSILON = 0.01f;
    public static final float MIN_USABLE_BASE_SPEED = 0.999f;

    private ToolEvaluator() {
    }

    // Matches PlayerEntity.getDigSpeed() Efficiency bonus
    public static float computeEffectiveSpeed(float baseDestroySpeed, int efficiencyLevel) {
        if (Float.isNaN(baseDestroySpeed) || baseDestroySpeed <= 0.0f) {
            return 0.0f;
        }
        if (baseDestroySpeed > 1.0f && efficiencyLevel > 0) {
            return baseDestroySpeed + (float) (efficiencyLevel * efficiencyLevel + 1);
        }
        return baseDestroySpeed;
    }

    public static boolean isToolUsable(
            boolean empty,
            float baseDestroySpeed,
            float effectiveSpeed,
            boolean ticBroken,
            boolean isSilentGear,
            boolean damageable,
            boolean unbreakable,
            int damage,
            int maxDamage,
            boolean protectLowDurability,
            int minDurability,
            boolean isEnergyTool,
            boolean energyEmpty
    ) {
        if (empty) {
            return true;
        }
        if (ticBroken) {
            return false;
        }
        // Silent Gear GearHelper.isBroken() triggers at damage >= maxDamage - 1
        if (isSilentGear && !unbreakable && maxDamage > 0 && (maxDamage - damage) <= 1) {
            return false;
        }
        if (protectLowDurability && damageable && !unbreakable && maxDamage > 0 && minDurability > 0) {
            int remaining = maxDamage - damage;
            if (remaining <= minDurability) {
                return false;
            }
        }
        // Broken Tinkers (0.3f), broken Silent Gear (0.25f/0.0f), and unpowered Mekanism tools (0.0f)
        if (Float.isNaN(baseDestroySpeed) || baseDestroySpeed < MIN_USABLE_BASE_SPEED) {
            return false;
        }
        if (isEnergyTool && (energyEmpty || effectiveSpeed <= 1.0f + SPEED_EPSILON)) {
            return false;
        }
        return true;
    }

    public static boolean shouldSkipBlock(boolean isAir, float blockHardness, boolean skipInstantBreak) {
        if (isAir) {
            return true;
        }
        if (Float.isNaN(blockHardness) || blockHardness < 0.0f) {
            return true;
        }
        return skipInstantBreak && blockHardness == 0.0f;
    }

    public static boolean isStrictlyBetter(ToolCandidate candidate, ToolCandidate currentBest) {
        if (candidate == null || !candidate.usable) {
            return false;
        }
        if (currentBest == null) {
            return true;
        }
        if (candidate.canHarvest && !currentBest.canHarvest) {
            return true;
        }
        return candidate.canHarvest == currentBest.canHarvest
                && candidate.effectiveSpeed > currentBest.effectiveSpeed + SPEED_EPSILON;
    }

    // Evaluates currentSlot first and only swaps if another usable slot is strictly better
    public static int selectBestHotbarSlot(ToolCandidate[] hotbar, int currentSlot, boolean blockRequiresTool) {
        if (hotbar == null || currentSlot < 0 || currentSlot >= hotbar.length) {
            return currentSlot;
        }
        ToolCandidate current = hotbar[currentSlot];
        if (current == null) {
            return currentSlot;
        }

        if (current.usable) {
            ToolCandidate best = current;
            for (int slot = 0; slot < hotbar.length; slot++) {
                if (slot == currentSlot) {
                    continue;
                }
                ToolCandidate candidate = hotbar[slot];
                if (candidate == null || !candidate.usable) {
                    continue;
                }
                if (isStrictlyBetter(candidate, best)) {
                    best = candidate;
                }
            }
            return best.slot;
        }

        // Current slot is broken/unpowered; only swap away if another slot actually helps mine this block
        ToolCandidate bestReplacement = null;
        for (int slot = 0; slot < hotbar.length; slot++) {
            if (slot == currentSlot) {
                continue;
            }
            ToolCandidate candidate = hotbar[slot];
            if (candidate == null || !candidate.usable) {
                continue;
            }
            boolean helpfulForBlock = (blockRequiresTool && candidate.canHarvest)
                    || candidate.effectiveSpeed > 1.0f + SPEED_EPSILON;
            if (!helpfulForBlock) {
                continue;
            }
            if (bestReplacement == null || isStrictlyBetter(candidate, bestReplacement)) {
                bestReplacement = candidate;
            }
        }
        return bestReplacement != null ? bestReplacement.slot : currentSlot;
    }
}
