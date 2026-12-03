package com.pkr.pkredition;

import org.lwjgl.glfw.GLFW;
import net.minecraft.client.settings.KeyBinding;
import net.minecraft.client.util.InputMappings;
import net.minecraftforge.client.settings.KeyConflictContext;
import net.minecraftforge.client.settings.KeyModifier;
import net.minecraftforge.fml.client.registry.ClientRegistry;

public final class PkrKeyBindings {
    public static final String CATEGORY = "key.categories.pkredition";
    public static final String TOGGLE_KEY_NAME = "key.pkredition.toggle";

    // Default F8 avoids conflicts with common modpack keybinds
    public static final KeyBinding TOGGLE_KEY = new KeyBinding(
            TOGGLE_KEY_NAME,
            KeyConflictContext.IN_GAME,
            KeyModifier.NONE,
            InputMappings.Type.KEYSYM,
            GLFW.GLFW_KEY_F8,
            CATEGORY
    );

    private PkrKeyBindings() {
    }

    public static void register() {
        ClientRegistry.registerKeyBinding(TOGGLE_KEY);
    }
}
