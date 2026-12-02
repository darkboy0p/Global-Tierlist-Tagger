package com.gtltagger.client;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import com.gtltagger.GTLTaggerMod;
import com.gtltagger.client.gui.GTLTaggerSettingsScreen;
import com.gtltagger.client.tracking.TrackingGlue;
import com.gtltagger.client.gui.PlayerSearchScreen;
import com.gtltagger.client.hud.GTLTaggerHud;
import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.data.TierDatabase;
import com.gtltagger.data.TierEntry;
import com.gtltagger.detect.KitDetector;
import com.gtltagger.gamemode.Gamemodes;

import java.util.HashMap;
import java.util.Map;

/**
 * Client entrypoint. GTLTagger is a client-only mod, so config, HUD,
 * keybinds and commands are all wired up here.
 *
 * Left and right each cycle their own gamemode (cycleLeft/RightGamemodeKey);
 * H opens the player-search screen. Commands: /gtltagger [settings|reload|status|detect|tracking].
 */
public class GTLTaggerClient implements ClientModInitializer {

    private static KeyBinding cycleLeftGamemodeKey;
    private static KeyBinding cycleRightGamemodeKey;
    private static KeyBinding openPlayerSearchKey;
    private static KeyBinding openSettingsKey;

    @Override
    public void onInitializeClient() {
        TierDatabase.load();
        GTLTaggerConfig config = GTLTaggerConfig.get();

        registerKeyBindings();
        registerTickHandler(config);
        registerHud();
        registerCommands();
        TrackingGlue.register();
    }

    /** Key category (1.21.9+ uses a Category object instead of a translation-key string). */
    private static final KeyBinding.Category CATEGORY =
            KeyBinding.Category.create(Identifier.of(GTLTaggerMod.MOD_ID, "main"));

    private static final Map<String, KeyBinding> BINDINGS = new HashMap<>();

    /** The registered keybinding for a translation key like "key.gtltagger.copy_tag", or null. */
    public static KeyBinding binding(String id) {
        return BINDINGS.get(id);
    }

    private static KeyBinding register(String id, int defaultKey) {
        KeyBinding binding = KeyBindingHelper.registerKeyBinding(
                new KeyBinding(id, InputUtil.Type.KEYSYM, defaultKey, CATEGORY));
        BINDINGS.put(id, binding);
        return binding;
    }

    private void registerKeyBindings() {
        cycleLeftGamemodeKey = register("key.gtltagger.cycle_left_gamemode", GLFW.GLFW_KEY_G);
        cycleRightGamemodeKey = register("key.gtltagger.cycle_right_gamemode", GLFW.GLFW_KEY_K);
        openPlayerSearchKey = register("key.gtltagger.open_player_search", GLFW.GLFW_KEY_H);
        openSettingsKey = register("key.gtltagger.open_settings", GLFW.GLFW_KEY_UNKNOWN);
    }

    private void registerTickHandler(GTLTaggerConfig config) {
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (cycleLeftGamemodeKey.wasPressed()) {
                config.gamemode1 = Gamemodes.next(config.gamemode1);
                config.save();
                feedback(client, "Left gamemode: " + config.gamemode1);
            }

            while (cycleRightGamemodeKey.wasPressed()) {
                config.gamemode2 = Gamemodes.next(config.gamemode2);
                config.save();
                feedback(client, "Right gamemode: " + config.gamemode2);
            }

            while (openPlayerSearchKey.wasPressed()) {
                if (client.currentScreen == null) {
                    client.setScreen(new PlayerSearchScreen(null));
                }
            }

            while (openSettingsKey.wasPressed()) {
                if (client.currentScreen == null) {
                    client.setScreen(new GTLTaggerSettingsScreen(null, config));
                }
            }
        });
    }

    private void registerHud() {
        HudRenderCallback.EVENT.register((drawContext, tickDelta) -> {
            GTLTaggerConfig config = GTLTaggerConfig.get();
            if (config.hudEnabled) {
                GTLTaggerHud.render(drawContext, config);
            }
        });
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> dispatcher.register(
                ClientCommandManager.literal("gtltagger")
                        .executes(ctx -> {
                            MinecraftClient.getInstance().setScreen(
                                    new GTLTaggerSettingsScreen(null, GTLTaggerConfig.get()));
                            return 1;
                        })
                        .then(ClientCommandManager.literal("settings").executes(ctx -> {
                            MinecraftClient.getInstance().setScreen(
                                    new GTLTaggerSettingsScreen(null, GTLTaggerConfig.get()));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("status").executes(ctx -> {
                            feedback(MinecraftClient.getInstance(), TierDatabase.statusLine());
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("detect").executes(ctx -> {
                            String kit = KitDetector.detect();
                            feedback(MinecraftClient.getInstance(), kit == null
                                    ? "No kit detected on this server (using " + GTLTaggerConfig.get().gamemode1 + ")"
                                    : "Detected kit: " + kit);
                            return 1;
                        }))
                        .then(TrackingGlue.command())
                        .then(ClientCommandManager.literal("reload").executes(ctx -> {
                            feedback(MinecraftClient.getInstance(), "Refreshing tier data from GlobalTierlist...");
                            TierDatabase.reload(success -> MinecraftClient.getInstance().execute(() ->
                                    feedback(MinecraftClient.getInstance(), success
                                            ? "Tier data refreshed"
                                            : "Refresh failed, see log (kept previous data)")));
                            return 1;
                        }))
        ));
    }


    private void feedback(MinecraftClient client, String message) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal("[GTLTagger] " + message), true);
        }
    }
}
