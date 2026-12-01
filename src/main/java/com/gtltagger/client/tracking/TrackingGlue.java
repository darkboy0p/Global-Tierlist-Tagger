package com.gtltagger.client.tracking;

import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.tracking.CombatTracker.Who;
import com.gtltagger.tracking.Disclosure;
import com.gtltagger.tracking.SessionJoiner;
import com.gtltagger.tracking.TickObserver;
import com.gtltagger.tracking.TrackingService;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The ONLY Minecraft-version-specific part of tracking (Yarn-mapped versions). Everything else lives in
 * com.gtltagger.tracking and has no Minecraft dependency. It uses just Fabric API events and plain entity getters
 * (no packet mixins). Every callback is wrapped so a failure here can never break the game.
 *
 * If this file ever fails to compile for a new Minecraft version, delete it together with its two call sites in
 * GTLTaggerClient (TrackingGlue.register() and .then(TrackingGlue.command())); the rest of the mod is unaffected.
 */
public final class TrackingGlue {

    private static boolean joined;
    private static volatile String lastServerUuid;
    private static volatile String lastServerName;

    private TrackingGlue() {
    }

    public static void register() {
        try {
            TrackingService.get().init(FabricLoader.getInstance().getConfigDir(), GTLTaggerConfig.get(), new Joiner(), new Plat());
            ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
                joined = false;
                TrackingService.get().onDisconnect(System.currentTimeMillis());
            });
            ClientTickEvents.END_CLIENT_TICK.register(TrackingGlue::onTick);
            ClientReceiveMessageEvents.GAME.register((message, overlay) -> onGameMessage(message));
        } catch (Throwable t) {
            // tracking stays unavailable; nothing else is affected
        }
    }

    private static Who selfWho(MinecraftClient mc) {
        return mc.player == null ? null : new Who(mc.player.getUuid().toString(), mc.player.getName().getString());
    }

    private static void onTick(MinecraftClient mc) {
        try {
            if (mc.player != null) {
                lastServerUuid = mc.player.getUuid().toString();
                lastServerName = mc.player.getName().getString();
            }
            TrackingService svc = TrackingService.get();
            if (!svc.active() || mc.player == null || mc.world == null) {
                return;
            }
            long now = System.currentTimeMillis();
            if (!joined) {
                joined = true;
                svc.onJoin(selfWho(mc), now);
            }
            TickObserver.Snap self = snap(mc.player, mc);
            List<TickObserver.Snap> others = new ArrayList<>();
            for (var p : mc.world.getPlayers()) {
                if (p != mc.player && mc.player.distanceTo(p) <= 48.0F) {
                    others.add(snap(p, mc));
                }
            }
            svc.onTick(self, others, now);
        } catch (Throwable ignored) {
            // never break the game
        }
    }

    private static TickObserver.Snap snap(net.minecraft.entity.player.PlayerEntity p, MinecraftClient mc) {
        return new TickObserver.Snap(p.getUuid().toString(), p.getName().getString(),
                p.getHealth() <= 0.0F || p.isDead(), p.hurtTime, p.handSwinging, p == mc.player ? 0.0 : mc.player.distanceTo(p));
    }

    /** Structured death message (translation key + args). Only deaths involving the local player are used. */
    private static void onGameMessage(Text message) {
        try {
            TrackingService svc = TrackingService.get();
            MinecraftClient mc = MinecraftClient.getInstance();
            if (!svc.active() || mc.player == null || mc.world == null) {
                return;
            }
            if (!(message.getContent() instanceof TranslatableTextContent t) || !t.getKey().startsWith("death.")) {
                return;
            }
            Object[] args = t.getArgs();
            if (args.length < 1) {
                return;
            }
            Map<String, Who> byName = new HashMap<>();
            for (var p : mc.world.getPlayers()) {
                byName.put(p.getName().getString().toLowerCase(), new Who(p.getUuid().toString(), p.getName().getString()));
            }
            Who victim = byName.get(text(args[0]).toLowerCase());
            Who killer = args.length >= 2 ? byName.get(text(args[1]).toLowerCase()) : null;
            if (victim != null) {
                svc.onDeathMessage(victim, killer != null && !killer.uuid().equals(victim.uuid()) ? killer : null, System.currentTimeMillis());
            }
        } catch (Throwable ignored) {
            // never break the game
        }
    }

    private static String text(Object o) {
        return o instanceof Text t ? t.getString() : String.valueOf(o);
    }

    // ------------------------------------------------------------------ platform + Mojang session

    private static final class Plat implements TrackingService.Platform {
        @Override
        public String modVersion() {
            return FabricLoader.getInstance().getModContainer("gtltagger").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        }

        @Override
        public String mcVersion() {
            return FabricLoader.getInstance().getModContainer("minecraft").map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        }

        @Override
        public Who currentSelf() {
            return selfWho(MinecraftClient.getInstance());
        }

        @Override
        public void say(String line) {
            say(MinecraftClient.getInstance(), line);
        }
    }

    static void say(MinecraftClient mc, String line) {
        mc.execute(() -> {
            if (mc.player != null) {
                mc.player.sendMessage(Text.literal("[GTLTagger] " + line), false);
            }
        });
    }

    private static final class Joiner implements SessionJoiner {
        @Override
        public String uuid() {
            if (lastServerUuid != null) return lastServerUuid;
            MinecraftClient mc = MinecraftClient.getInstance();
            UUID u = mc.getSession().getUuidOrNull();
            return u == null ? null : u.toString();
        }

        @Override
        public String name() {
            if (lastServerName != null) return lastServerName;
            return MinecraftClient.getInstance().getSession().getUsername();
        }

        @Override
        public void join(String serverId) {
            // No Mojang session challenge is used by automatic tracking authentication.
        }
    }

    // ------------------------------------------------------------------ /gtltagger tracking ...

    private static int lines(List<String> lines) {
        MinecraftClient mc = MinecraftClient.getInstance();
        for (String l : lines) {
            say(mc, l);
        }
        return 1;
    }

    public static LiteralArgumentBuilder<FabricClientCommandSource> command() {
        TrackingService s = TrackingService.get();
        return ClientCommandManager.literal("tracking")
                .executes(ctx -> lines(s.statusLines()))
                .then(ClientCommandManager.literal("status").executes(ctx -> lines(s.statusLines())))
                .then(ClientCommandManager.literal("info").executes(ctx -> lines(Disclosure.lines())))
                .then(ClientCommandManager.literal("on")
                        .executes(ctx -> {
                            lines(Disclosure.lines());
                            return lines(List.of("To opt in, run: /gtltagger tracking on confirm"));
                        })
                        .then(ClientCommandManager.literal("confirm").executes(ctx -> lines(s.enableConfirmed()))))
                .then(ClientCommandManager.literal("off").executes(ctx -> lines(s.disable())))
                .then(ClientCommandManager.literal("clear").executes(ctx -> lines(s.clearQueue())))
                .then(ClientCommandManager.literal("export").executes(ctx -> lines(s.export())))
                .then(ClientCommandManager.literal("delete").executes(ctx -> lines(s.requestDeletion())));
    }
}
