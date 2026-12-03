package com.pkr.pkredition;

public final class ToolCandidate {
    public final int slot;
    public final boolean empty;
    public final boolean usable;
    public final boolean canHarvest;
    public final float baseSpeed;
    public final float effectiveSpeed;

    public ToolCandidate(
            int slot,
            boolean empty,
            boolean usable,
            boolean canHarvest,
            float baseSpeed,
            float effectiveSpeed
    ) {
        this.slot = slot;
        this.empty = empty;
        this.usable = usable;
        this.canHarvest = canHarvest;
        this.baseSpeed = baseSpeed;
        this.effectiveSpeed = effectiveSpeed;
    }

    public static ToolCandidate emptyHand(int slot, boolean blockRequiresTool) {
        return new ToolCandidate(slot, true, true, !blockRequiresTool, 1.0f, 1.0f);
    }

    @Override
    public String toString() {
        return "ToolCandidate{slot=" + slot
                + ", empty=" + empty
                + ", usable=" + usable
                + ", canHarvest=" + canHarvest
                + ", baseSpeed=" + baseSpeed
                + ", effectiveSpeed=" + effectiveSpeed + '}';
    }
}
