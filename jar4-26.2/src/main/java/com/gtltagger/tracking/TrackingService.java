package com.gtltagger.tracking;

import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.data.TierDatabase;
import com.gtltagger.detect.KitDetector;
import com.gtltagger.tracking.CombatTracker.Who;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Orchestrates tracking. Tracking is OFF by default and records/uploads NOTHING until the player has explicitly
 * opted in ({@code /gtltagger tracking on confirm}). All file and network work runs on one background thread;
 * the game thread only feeds in observations (cheap, in-memory). Any failure is swallowed here so tracking can
 * never break the rest of the mod.
 */
public final class TrackingService {

    public static final int POLICY_VERSION = 1;
    private static final TrackingService INSTANCE = new TrackingService();

    public static TrackingService get() {
        return INSTANCE;
    }

    /** Things only the Minecraft-version-specific code can provide. */
    public interface Platform {
        String modVersion();

        String mcVersion();

        /** The local player (uuid + name) if currently in a world, else null. */
        Who currentSelf();

        /** Show a chat line to the player. Must be safe to call from any thread. */
        void say(String line);
    }

    private GTLTaggerConfig cfg;
    private Platform platform;
    private SessionJoiner joiner;
    private EventQueue queue;
    private UploadWorker worker;
    private SessionTracker sessions;
    private CombatTracker combat;
    private TickObserver observer;
    private Path dir;
    private ScheduledExecutorService exec;
    private ScheduledFuture<?> nextStep;
    private boolean initialized;

    private TrackingService() {
    }

    // ------------------------------------------------------------------ lifecycle

    public synchronized void init(Path configDir, GTLTaggerConfig config, SessionJoiner sessionJoiner, Platform plat) {
        init(configDir, config, sessionJoiner, plat, new JdkHttpTransport());
    }

    synchronized void init(Path configDir, GTLTaggerConfig config, SessionJoiner sessionJoiner, Platform plat, HttpTransport http) {
        if (initialized) {
            return;
        }
        try {
            this.cfg = config;
            this.joiner = sessionJoiner;
            this.platform = plat;
            this.dir = configDir;
            this.queue = new EventQueue(configDir.resolve("gtltagger-tracking-queue.jsonl"), 5000, 4L * 1024 * 1024);
            this.sessions = new SessionTracker(configDir.resolve("gtltagger-tracking-session.json"), this::record);
            this.worker = new UploadWorker(queue, new TrackingApi(config.trackingApiUrl, http), sessionJoiner, new UploadWorker.Settings() {
                @Override
                public boolean uploadsAllowed() {
                    return active();
                }

                @Override
                public String modVersion() {
                    return platform.modVersion();
                }
            }, null);
            this.exec = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "gtltagger-tracking");
                t.setDaemon(true);
                return t;
            });
            Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "gtltagger-tracking-shutdown"));
            exec.execute(() -> safely(() -> sessions.recoverFromCrash(System.currentTimeMillis())));
            schedule(UploadWorker.IDLE_MS);
            initialized = true;
        } catch (Throwable t) {
            initialized = false;                           // tracking stays unavailable; the rest of the mod is unaffected
        }
    }

    private void shutdown() {
        try {
            if (exec != null) {
                exec.shutdown();
                exec.awaitTermination(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void safely(Runnable r) {
        try {
            r.run();
        } catch (Throwable ignored) {
            // tracking must never throw into the game
        }
    }

    /** Enabled AND the current policy version was acknowledged. */
    public boolean active() {
        return initialized && cfg != null && cfg.trackingEnabled && cfg.trackingConsentVersion >= POLICY_VERSION;
    }

    private synchronized void schedule(long delayMs) {
        if (exec == null || exec.isShutdown()) {
            return;
        }
        if (nextStep != null) {
            nextStep.cancel(false);
        }
        nextStep = exec.schedule(() -> {
            long d = UploadWorker.IDLE_MS;
            try {
                d = worker.step(System.currentTimeMillis());
            } catch (Throwable ignored) {
                d = 60_000;
            }
            schedule(Math.max(250, d));
        }, Math.max(250, delayMs), TimeUnit.MILLISECONDS);
    }

    // ------------------------------------------------------------------ events in

    /** Sink for all tracking events: adds client info and persists them asynchronously (only while active). */
    private void record(Map<String, Object> event) {
        if (!active()) {
            return;
        }
        Map<String, Object> client = new LinkedHashMap<>();
        client.put("mod_version", platform.modVersion());
        client.put("mc_version", platform.mcVersion());
        event.put("client", client);
        exec.execute(() -> safely(() -> queue.append(event)));
    }

    private CombatTracker.Env env() {
        return new CombatTracker.Env() {
            @Override
            public long nowMs() {
                return System.currentTimeMillis();
            }

            @Override
            public String gamemode() {
                try {
                    return KitDetector.detect();
                } catch (Throwable t) {
                    return null;
                }
            }

            @Override
            public TierRef tier(Who who, String gamemode) {
                try {
                    return TierRef.forPlayer(who.name(), gamemode);
                } catch (Throwable t) {
                    return TierRef.UNKNOWN;
                }
            }

            @Override
            public String sessionId() {
                return sessions.currentId();
            }

            @Override
            public String newId() {
                return UUID.randomUUID().toString();
            }
        };
    }

    /** Local player joined a world/server. */
    public void onJoin(Who self, long now) {
        if (!initialized) {
            return;
        }
        safely(() -> {
            combat = new CombatTracker(self, env(), this::record, null);
            observer = new TickObserver(combat);
            if (active()) {
                sessions.start(now);
            }
        });
    }

    public void onDisconnect(long now) {
        if (!initialized) {
            return;
        }
        safely(() -> {
            if (combat != null) {
                combat.onDisconnect(now);
            }
            sessions.end(now, "disconnect");
            combat = null;
            observer = null;
            if (active()) {
                schedule(1_000);                            // upload what we have soon after leaving
            }
        });
    }

    /** Called every client tick with snapshots of the local player and nearby players. Cheap and exception-safe. */
    public void onTick(TickObserver.Snap self, List<TickObserver.Snap> others, long now) {
        if (initialized && cfg != null && platform != null && !cfg.trackingNoticeShown) {
            cfg.trackingNoticeShown = true;
            cfg.save();
            platform.say("GTLTagger gameplay tracking is ON by default. It records your fights and player statistics for GlobalTierlist.");
            platform.say("You can turn it off any time with /gtltagger tracking off. Run /gtltagger tracking info for full details.");
        }
        if (!active() || observer == null) {
            return;
        }
        safely(() -> {
            observer.onTick(self, others, now);
            sessions.heartbeat(now);
        });
    }

    /** A structured death message (translation key + args) resolved to players. Only deaths involving us are kept. */
    public void onDeathMessage(Who victim, Who killerOrNull, long now) {
        if (!active() || combat == null) {
            return;
        }
        safely(() -> combat.onDeath(victim, killerOrNull, CombatTracker.Conf.DETECTED, "client:death_message", now));
    }

    // ------------------------------------------------------------------ user controls

    public synchronized List<String> enableConfirmed() {
        if (!initialized) {
            return List.of("Tracking is unavailable (it failed to start; the rest of GTLTagger is unaffected).");
        }
        cfg.trackingConsentVersion = POLICY_VERSION;
        cfg.trackingEnabled = true;
        cfg.save();
        worker.resetAuth();
        Who self = platform.currentSelf();
        if (self != null) {
            onJoin(self, System.currentTimeMillis());
        }
        schedule(1_000);
        return List.of("Tracking is now ON. Only your own fights are recorded. Turn it off any time with /gtltagger tracking off.");
    }

    public synchronized List<String> disable() {
        if (!initialized) {
            return List.of("Tracking is already off.");
        }
        boolean was = cfg.trackingEnabled;
        cfg.trackingEnabled = false;
        cfg.save();
        safely(() -> {
            sessions.discard();
            combat = null;
            observer = null;
        });
        exec.execute(() -> safely(() -> worker.notifyOptOut(System.currentTimeMillis())));
        List<String> out = new ArrayList<>();
        out.add(was ? "Tracking is now OFF. Nothing new is recorded or uploaded." : "Tracking was already off.");
        out.add(queue.size() + " pending event(s) stay on this computer and are NOT uploaded. /gtltagger tracking clear removes them; /gtltagger tracking delete also deletes what was uploaded.");
        return out;
    }

    public List<String> clearQueue() {
        if (!initialized) {
            return List.of("Tracking is unavailable.");
        }
        int n = queue.size();
        queue.clear();
        return List.of("Removed " + n + " pending event(s) from this computer.");
    }

    public List<String> export() {
        if (!initialized) {
            return List.of("Tracking is unavailable.");
        }
        try {
            Path p = queue.export(dir.resolve("gtltagger-tracking-export.json"));
            return List.of("Wrote " + queue.size() + " pending event(s) to " + p + " so you can inspect exactly what would be sent.");
        } catch (IOException e) {
            return List.of("Export failed: " + e.getMessage());
        }
    }

    /** Opt out and ask the API to delete everything this account uploaded. Result is reported via Platform.say. */
    public synchronized List<String> requestDeletion() {
        if (!initialized) {
            return List.of("Tracking is unavailable.");
        }
        cfg.trackingEnabled = false;
        cfg.save();
        queue.clear();
        safely(() -> {
            sessions.discard();
            combat = null;
            observer = null;
        });
        exec.execute(() -> {
            try {
                Map<String, Object> r = worker.requestDeletion(System.currentTimeMillis());
                platform.say("Tracking data deletion requested and confirmed by the server: " + MiniJson.write(r.get("deleted")));
            } catch (Throwable t) {
                platform.say("Could not reach the server to delete your uploaded data (" + t.getMessage()
                        + "). Tracking is off and your local queue was cleared; run /gtltagger tracking delete again when online.");
            }
        });
        return List.of("Tracking is OFF and the local queue was cleared. Asking the server to delete your uploaded tracking data...");
    }

    public List<String> statusLines() {
        List<String> l = new ArrayList<>();
        if (!initialized) {
            l.add("Tracking: unavailable (failed to start; the rest of the mod works normally)");
            return l;
        }
        l.add("Tracking: " + (cfg.trackingEnabled ? "ON" : "OFF") + (cfg.trackingConsentVersion >= POLICY_VERSION ? " (consent given, policy v" + cfg.trackingConsentVersion + ")" : " (no consent given)"));
        String uuid = joiner == null ? null : joiner.uuid();
        l.add("Account: " + (uuid == null ? "not signed in" : uuid.length() > 14 && uuid.charAt(14) == '4' ? "premium (can upload)" : "offline/cracked (cannot upload)"));
        l.add("Pending local events: " + queue.size() + (queue.dropped() > 0 ? " (" + queue.dropped() + " dropped because the local limit was reached)" : "")
                + (queue.corruptSkipped() > 0 ? " (" + queue.corruptSkipped() + " unreadable line(s) skipped)" : ""));
        l.add("Uploaded by server: " + worker.accepted() + " accepted, " + worker.duplicates() + " duplicate, " + worker.rejected() + " rejected"
                + (worker.lastRejectReason() != null ? " (last reason: " + worker.lastRejectReason() + ")" : ""));
        l.add("Last upload attempt: " + worker.lastResult());
        if (worker.blockedReason() != null) {
            l.add("Uploads blocked: " + worker.blockedReason());
        }
        l.add("Tier data: " + TierDatabase.statusLine());
        return l;
    }
}
