package com.pkr.pkredition;

import java.lang.reflect.Method;
import net.minecraft.block.BlockState;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.client.multiplayer.PlayerController;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.network.play.client.CHeldItemChangePacket;
import net.minecraftforge.common.ToolType;
import net.minecraftforge.energy.CapabilityEnergy;
import net.minecraftforge.energy.IEnergyStorage;
import net.minecraftforge.fml.common.ObfuscationReflectionHelper;

public final class MinecraftToolInspector {
    private static volatile boolean syncLookupAttempted = false;
    private static volatile Method syncCurrentPlayItemMethod = null;

    private MinecraftToolInspector() {
    }

    public static ToolCandidate inspectSlot(
            int slot,
            ItemStack stack,
            BlockState state,
            PlayerEntity player,
            boolean blockRequiresTool,
            boolean protectLowDurability,
            int minDurability
    ) {
        // stack.isEmpty()
        if (stack == null || stack.func_190926_b()) {
            return ToolCandidate.emptyHand(slot, blockRequiresTool);
        }

        // stack.getDestroySpeed(state) + Efficiency level
        float baseSpeed = stack.func_150997_a(state);
        int efficiencyLevel = EnchantmentHelper.func_77506_a(Enchantments.field_185305_q, stack);
        float effectiveSpeed = ToolEvaluator.computeEffectiveSpeed(baseSpeed, efficiencyLevel);

        CompoundNBT tag = stack.func_77978_p();
        boolean unbreakable = tag != null && tag.func_74767_n("Unbreakable");
        boolean ticBroken = tag != null && tag.func_74767_n("tic_broken");
        boolean isSilentGear = tag != null && tag.func_74764_b("SGear_Data");
        boolean hasMekData = tag != null && tag.func_74764_b("mekData");

        // isDamageable / getDamage / getMaxDamage
        boolean damageable = stack.func_77984_f();
        int damage = stack.func_77952_i();
        int maxDamage = stack.func_77958_k();

        boolean hasEnergyCapability = false;
        boolean energyEmpty = false;
        if (CapabilityEnergy.ENERGY != null) {
            try {
                IEnergyStorage storage = stack.getCapability(CapabilityEnergy.ENERGY).orElse(null);
                if (storage != null && storage.getMaxEnergyStored() > 0) {
                    hasEnergyCapability = true;
                    if (storage.getEnergyStored() <= 0) {
                        energyEmpty = true;
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }

        boolean usable = ToolEvaluator.isToolUsable(
                false,
                baseSpeed,
                effectiveSpeed,
                ticBroken,
                isSilentGear,
                damageable,
                unbreakable,
                damage,
                maxDamage,
                protectLowDurability,
                minDurability,
                hasEnergyCapability || hasMekData,
                energyEmpty
        );

        boolean canHarvest = usable && canStackHarvestBlock(stack, state, player, blockRequiresTool);
        return new ToolCandidate(slot, false, usable, canHarvest, baseSpeed, effectiveSpeed);
    }

    // Matches ForgeHooks.canHarvestBlock without mutating player.inventory.currentItem
    private static boolean canStackHarvestBlock(
            ItemStack stack,
            BlockState state,
            PlayerEntity player,
            boolean blockRequiresTool
    ) {
        if (!blockRequiresTool) {
            return true;
        }

        ToolType requiredTool = state.getHarvestTool();
        if (requiredTool != null) {
            int toolLevel = stack.getHarvestLevel(requiredTool, player, state);
            if (toolLevel >= 0) {
                return toolLevel >= state.getHarvestLevel();
            }
        }

        return stack.func_150998_b(state);
    }

    // Invokes private PlayerController.syncCurrentPlayItem() (func_78750_j) so the server sees the swap immediately
    public static void syncCurrentPlayItem(PlayerController controller, ClientPlayerEntity player, int newSlot) {
        if (controller != null) {
            Method method = getSyncCurrentPlayItemMethod();
            if (method != null) {
                try {
                    method.invoke(controller);
                    return;
                } catch (Exception ex) {
                    PkrEditionMod.LOGGER.debug("Reflective syncCurrentPlayItem failed: {}", ex.getMessage());
                }
            }
        }

        if (player != null && player.field_71174_a != null) {
            player.field_71174_a.func_147297_a(new CHeldItemChangePacket(newSlot));
        }
    }

    private static Method getSyncCurrentPlayItemMethod() {
        if (!syncLookupAttempted) {
            synchronized (MinecraftToolInspector.class) {
                if (!syncLookupAttempted) {
                    try {
                        syncCurrentPlayItemMethod = ObfuscationReflectionHelper.findMethod(
                                PlayerController.class,
                                "func_78750_j"
                        );
                    } catch (Exception ex) {
                        PkrEditionMod.LOGGER.debug("Could not find PlayerController.func_78750_j: {}", ex.getMessage());
                        syncCurrentPlayItemMethod = null;
                    } finally {
                        syncLookupAttempted = true;
                    }
                }
            }
        }
        return syncCurrentPlayItemMethod;
    }
}
