package com.gtltagger.client.tracking;

import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.tracking.CombatTracker.Who;
import com.gtltagger.tracking.Disclosure;
import com.gtltagger.tracking.SessionJoiner;
import com.gtltagger.tracking.TickObserver;
import com.gtltagger.tracking.TrackingService;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The ONLY Minecraft-version-specific part of tracking (Mojang-mapped, unobfuscated 26.x versions). Everything else lives in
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

    private static Who selfWho(Minecraft mc) {
        return mc.player == null ? null : new Who(mc.player.getUUID().toString(), mc.player.getName().getString());
    }

    private static void onTick(Minecraft mc) {
        try {
            if (mc.player != null) {
                lastServerUuid = mc.player.getUUID().toString();
                lastServerName = mc.player.getName().getString();
            }
            TrackingService svc = TrackingService.get();
            if (!svc.active() || mc.player == null || mc.level == null) {
                return;
            }
            long now = System.currentTimeMillis();
            if (!joined) {
                joined = true;
                svc.onJoin(selfWho(mc), now);
            }
            TickObserver.Snap self = snap(mc.player, mc);
            List<TickObserver.Snap> others = new ArrayList<>();
            for (var p : mc.level.players()) {
                if (p != mc.player && mc.player.distanceTo(p) <= 48.0F) {
                    others.add(snap(p, mc));
                }
            }
            svc.onTick(self, others, now);
        } catch (Throwable ignored) {
            // never break the game
        }
    }

    private static TickObserver.Snap snap(net.minecraft.world.entity.player.Player p, Minecraft mc) {
        return new TickObserver.Snap(p.getUUID().toString(), p.getName().getString(),
                p.getHealth() <= 0.0F || p.isDeadOrDying(), p.hurtTime, isSwinging(p), p == mc.player ? 0.0 : mc.player.distanceTo(p));
    }

    // Field/method names for "is mid arm-swing" differ between 26.x builds, so look them up by name at runtime
    // instead of at compile time (a missing name only disables hit attribution, it can never break the build or game).
    private static volatile java.lang.reflect.Field swingField;
    private static volatile java.lang.reflect.Method swingMethod;
    private static volatile boolean swingResolved;

    private static boolean isSwinging(Object p) {
        try {
            if (!swingResolved) {
                for (String n : new String[]{"swinging", "handSwinging"}) {
                    try {
                        java.lang.reflect.Field f = net.minecraft.world.entity.LivingEntity.class.getField(n);
                        if (f.getType() == boolean.class) {
                            swingField = f;
                            break;
                        }
                    } catch (Throwable ignored) {
                        // try next name
                    }
                }
                if (swingField == null) {
                    try {
                        swingMethod = net.minecraft.world.entity.LivingEntity.class.getMethod("getAttackAnim", float.class);
                    } catch (Throwable ignored) {
                        // no swing information available
                    }
                }
                swingResolved = true;
            }
            if (swingField != null) {
                return swingField.getBoolean(p);
            }
            if (swingMethod != null) {
                return ((Float) swingMethod.invoke(p, 0.0F)) > 0.0F;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return false;
    }

    /** Structured death message (translation key + args). Only deaths involving the local player are used. */
    private static void onGameMessage(Component message) {
        try {
            TrackingService svc = TrackingService.get();
            Minecraft mc = Minecraft.getInstance();
            if (!svc.active() || mc.player == null || mc.level == null) {
                return;
            }
            if (!(message.getContents() instanceof TranslatableContents t) || !t.getKey().startsWith("death.")) {
                return;
            }
            Object[] args = t.getArgs();
            if (args.length < 1) {
                return;
            }
            Map<String, Who> byName = new HashMap<>();
            for (var p : mc.level.players()) {
                byName.put(p.getName().getString().toLowerCase(), new Who(p.getUUID().toString(), p.getName().getString()));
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
        return o instanceof Component t ? t.getString() : String.valueOf(o);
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
            return selfWho(Minecraft.getInstance());
        }

        @Override
        public void say(String line) {
            TrackingGlue.say(Minecraft.getInstance(), line);
        }
    }

    static void say(Minecraft mc, String line) {
        mc.execute(() -> {
            if (mc.player != null) {
                mc.player.sendSystemMessage(Component.literal("[GTLTagger] " + line));
            }
        });
    }

    /**
     * Reflection on purpose: the game is unobfuscated from 26.1, so these official names exist at runtime, and a rename in
     * a future release makes tracking report "session not accessible" instead of breaking the build.
     */
    private static final class Joiner implements SessionJoiner {
        private static Object call(Object target, String name, Object... args) throws Exception {
            for (java.lang.reflect.Method m : target.getClass().getMethods()) {
                if (m.getName().equals(name) && m.getParameterCount() == args.length) {
                    m.setAccessible(true);
                    return m.invoke(target, args);
                }
            }
            throw new NoSuchMethodException(name);
        }

        private static Object user() throws Exception {
            return call(Minecraft.getInstance(), "getUser");
        }

        @Override
        public String uuid() {
            try {
                if (lastServerUuid != null) return lastServerUuid;
                Object u = call(user(), "getProfileId");
                return u == null ? null : u.toString();
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public String name() {
            try {
                if (lastServerName != null) return lastServerName;
                return String.valueOf(call(user(), "getName"));
            } catch (Exception e) {
                return null;
            }
        }

        @Override
        public void join(String serverId) {
            // No Mojang session challenge is used by automatic tracking authentication.
        }
    }

    // ------------------------------------------------------------------ /gtltagger tracking ...

    private static int lines(List<String> lines) {
        Minecraft mc = Minecraft.getInstance();
        for (String l : lines) {
            say(mc, l);
        }
        return 1;
    }

    public static LiteralArgumentBuilder<FabricClientCommandSource> command() {
        TrackingService s = TrackingService.get();
        return ClientCommands.literal("tracking")
                .executes(ctx -> lines(s.statusLines()))
                .then(ClientCommands.literal("status").executes(ctx -> lines(s.statusLines())))
                .then(ClientCommands.literal("info").executes(ctx -> lines(Disclosure.lines())))
                .then(ClientCommands.literal("on").executes(ctx -> lines(s.enableConfirmed())))
                .then(ClientCommands.literal("off").executes(ctx -> lines(s.disable())))
                .then(ClientCommands.literal("clear").executes(ctx -> lines(s.clearQueue())))
                .then(ClientCommands.literal("export").executes(ctx -> lines(s.export())))
                .then(ClientCommands.literal("delete").executes(ctx -> lines(s.requestDeletion())));
    }
}
