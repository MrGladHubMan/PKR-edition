package com.pkr.pkredition;

import net.minecraft.block.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.audio.SimpleSound;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.client.multiplayer.PlayerController;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.item.ItemStack;
import net.minecraft.util.SoundEvents;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.BlockRayTraceResult;
import net.minecraft.util.math.RayTraceResult;
import net.minecraft.util.text.IFormattableTextComponent;
import net.minecraft.util.text.TextFormatting;
import net.minecraft.util.text.TranslationTextComponent;
import net.minecraft.world.GameType;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

public final class AutoSwapHandler {
    private static final int HOTBAR_SIZE = 9;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onLeftClickBlock(PlayerInteractEvent.LeftClickBlock event) {
        if (event.getWorld() == null || !event.getWorld().field_72995_K) {
            return;
        }
        Minecraft mc = Minecraft.func_71410_x();
        if (mc == null || mc.field_71439_g == null || event.getPlayer() != mc.field_71439_g) {
            return;
        }
        tryAutoSwap(mc, event.getPos());
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.func_71410_x();
        if (mc == null) {
            return;
        }

        if (event.phase == TickEvent.Phase.START) {
            handleContinuousMiningSwap(mc);
            return;
        }

        if (event.phase == TickEvent.Phase.END) {
            handleToggleKey(mc);
            if (mc.field_71439_g != null) {
                UpdateChecker.tryNotifyPlayer(mc.field_71439_g);
            }
        }
    }

    @SubscribeEvent
    public void onClientLoggedIn(ClientPlayerNetworkEvent.LoggedInEvent event) {
        if (event.getPlayer() != null) {
            UpdateChecker.tryNotifyPlayer(event.getPlayer());
        }
    }

    private void handleContinuousMiningSwap(Minecraft mc) {
        if (!PkrConfig.isEnabled()) {
            return;
        }
        if (mc.field_71439_g == null || mc.field_71441_e == null || mc.field_71442_b == null) {
            return;
        }
        if (mc.field_71462_r != null) {
            return;
        }
        // gameSettings.keyBindAttack.isKeyDown()
        if (mc.field_71474_y == null || !mc.field_71474_y.field_74312_F.func_151470_d()) {
            return;
        }
        RayTraceResult hit = mc.field_71476_x;
        if (hit == null || hit.func_216346_c() != RayTraceResult.Type.BLOCK || !(hit instanceof BlockRayTraceResult)) {
            return;
        }

        tryAutoSwap(mc, ((BlockRayTraceResult) hit).func_216350_a());
    }

    private void handleToggleKey(Minecraft mc) {
        boolean toggled = false;
        boolean newState = false;
        while (PkrKeyBindings.TOGGLE_KEY.func_151468_f()) {
            if (mc.field_71439_g != null && mc.field_71462_r == null) {
                newState = PkrConfig.toggleEnabled();
                toggled = true;
            }
        }

        if (!toggled || mc.field_71439_g == null) {
            return;
        }

        if (PkrConfig.playToggleSound() && mc.func_147118_V() != null) {
            float pitch = newState ? 1.15f : 0.85f;
            mc.func_147118_V().func_147682_a(SimpleSound.func_184371_a(SoundEvents.field_187909_gi, pitch));
        }

        IFormattableTextComponent statusMessage = new TranslationTextComponent(
                "pkredition.actionbar.prefix",
                PkrEditionMod.VERSION
        ).func_240699_a_(TextFormatting.GOLD)
                .func_230529_a_(
                        new TranslationTextComponent("pkredition.actionbar.label")
                                .func_240699_a_(TextFormatting.WHITE)
                )
                .func_230529_a_(
                        new TranslationTextComponent(newState ? "pkredition.actionbar.on" : "pkredition.actionbar.off")
                                .func_240701_a_(newState ? TextFormatting.GREEN : TextFormatting.RED, TextFormatting.BOLD)
                );

        mc.field_71439_g.func_146105_b(statusMessage, true);
    }

    private void tryAutoSwap(Minecraft mc, BlockPos pos) {
        if (pos == null || !PkrConfig.isEnabled()) {
            return;
        }
        ClientPlayerEntity player = mc.field_71439_g;
        ClientWorld world = mc.field_71441_e;
        PlayerController controller = mc.field_71442_b;
        if (player == null || world == null || controller == null || mc.field_71462_r != null) {
            return;
        }

        // Skip Creative/Spectator and active hand use (eating, blocking, bow draw)
        GameType gameType = controller.func_178889_l();
        if (gameType == GameType.CREATIVE
                || gameType == GameType.SPECTATOR
                || player.func_184812_l_()
                || player.func_175149_v()
                || player.func_184587_cr()) {
            return;
        }

        BlockState state = world.func_180495_p(pos);
        if (state == null) {
            return;
        }

        boolean isAir = state.isAir(world, pos);
        float hardness = isAir ? 0.0f : state.func_185887_b(world, pos);
        if (ToolEvaluator.shouldSkipBlock(isAir, hardness, PkrConfig.skipInstantBreak())) {
            return;
        }

        int currentSlot = player.field_71071_by.field_70461_c;
        if (currentSlot < 0 || currentSlot >= HOTBAR_SIZE) {
            return;
        }

        boolean requiresTool = state.func_235783_q_();
        boolean protectLowDurability = PkrConfig.protectLowDurability();
        int minDurability = PkrConfig.getMinDurability();

        ToolCandidate[] hotbar = new ToolCandidate[HOTBAR_SIZE];
        for (int slot = 0; slot < HOTBAR_SIZE; slot++) {
            ItemStack stack = player.field_71071_by.func_70301_a(slot);
            hotbar[slot] = MinecraftToolInspector.inspectSlot(
                    slot,
                    stack,
                    state,
                    player,
                    requiresTool,
                    protectLowDurability,
                    minDurability
            );
        }

        int bestSlot = ToolEvaluator.selectBestHotbarSlot(hotbar, currentSlot, requiresTool);
        if (bestSlot != currentSlot) {
            player.field_71071_by.field_70461_c = bestSlot;
            MinecraftToolInspector.syncCurrentPlayItem(controller, player, bestSlot);
        }
    }
}
