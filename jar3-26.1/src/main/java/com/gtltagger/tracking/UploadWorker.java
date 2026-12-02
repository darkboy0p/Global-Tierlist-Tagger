package com.gtltagger.tracking;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Drives uploads: obtain a signed upload token -> register consent -> send batches -> remove acknowledged events.
 * One {@link #step} call does at most one network round trip and returns how long to wait before the next one,
 * so the logic is deterministic and testable; the real scheduling lives in TrackingService.
 *
 * Failure handling: network errors, 429 and 5xx back off exponentially (5 s doubling up to 15 min, +-20 % jitter);
 * 401 re-authenticates; 413 halves the batch; 403 consent_required re-registers consent.
 * uploads for this account. Events are removed from the queue ONLY after the server acknowledged them.
 */
public final class UploadWorker {

    public static final long IDLE_MS = 30_000;
    private static final long BASE_BACKOFF_MS = 5_000;
    private static final long MAX_BACKOFF_MS = 15 * 60_000L;
    private static final int MAX_BATCH = 50;

    public interface Settings {
        /** True only while tracking is enabled AND consent was given. */
        boolean uploadsAllowed();

        String modVersion();
    }

    private final EventQueue queue;
    private final TrackingApi api;
    private final SessionJoiner joiner;
    private final Settings settings;
    private final Random rnd;

    private String token;
    private long tokenExpiresAt;
    private boolean consentSynced;
    private int failures;
    private int unauthorized;
    private int batchSize = MAX_BATCH;
    private long nextAttemptAt;
    private String blockedReason;
    private String lastResult = "no upload attempted yet";
    private long lastSuccessAt;
    private long accepted;
    private long duplicates;
    private long rejected;
    private String lastRejectReason;

    public UploadWorker(EventQueue queue, TrackingApi api, SessionJoiner joiner, Settings settings, Random rnd) {
        this.queue = queue;
        this.api = api;
        this.joiner = joiner;
        this.settings = settings;
        this.rnd = rnd == null ? new Random() : rnd;
    }

    /** @return delay in ms until the next step is useful. */
    public long step(long now) {
        if (!settings.uploadsAllowed() || queue.size() == 0) {
            return IDLE_MS;
        }
        if (blockedReason != null) {
            return MAX_BACKOFF_MS;
        }
        if (now < nextAttemptAt) {
            return nextAttemptAt - now;
        }
        List<Map<String, Object>> batch = new ArrayList<>();
        try {
            ensureToken(now);
            if (!consentSynced) {
                api.setConsent(token, "opted_in", false);
                consentSynced = true;
            }
            batch = queue.peek(batchSize);
            Map<String, Object> res = api.postEvents(token, batch, settings.modVersion());
            handleResults(res);
            failures = 0;
            unauthorized = 0;
            lastSuccessAt = now;
            lastResult = "ok (" + Instant.ofEpochMilli(now) + ")";
            return queue.size() > 0 ? 250 : IDLE_MS;
        } catch (TrackingApi.ApiException e) {
            return onError(e, batch, now);
        } catch (Exception e) {                                      // identity unavailable or token issue failed
            lastResult = "authentication failed: " + e.getMessage();
            return backoff(now);
        }
    }

    private void ensureToken(long now) throws Exception {
        if (token != null && tokenExpiresAt - now > 5 * 60_000L) return;
        String uuid = joiner.uuid();
        String name = joiner.name();
        if (uuid == null || name == null || uuid.isBlank() || name.isBlank()) {
            throw new IllegalStateException("Join a Minecraft server before uploading tracking data");
        }
        Map<String, Object> response = api.authIssue(uuid, name);
        token = (String) response.get("token");
        try {
            tokenExpiresAt = Instant.parse(String.valueOf(response.get("expires_at"))).toEpochMilli();
        } catch (RuntimeException e) {
            tokenExpiresAt = now + 60 * 60_000L;
        }
        consentSynced = false;
    }

    @SuppressWarnings("unchecked")
    private void handleResults(Map<String, Object> res) {
        Set<String> done = new HashSet<>();
        Object list = res.get("results");
        if (list instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Object id = ((Map<String, Object>) m).get("event_id");
                    String st = String.valueOf(((Map<String, Object>) m).get("status"));
                    if (id instanceof String s) {
                        done.add(s);
                        switch (st) {
                            case "accepted" -> accepted++;
                            case "duplicate" -> duplicates++;
                            default -> {
                                rejected++;
                                Object reason = ((Map<String, Object>) m).get("reason");
                                lastRejectReason = reason == null ? "rejected" : reason.toString();
                            }
                        }
                    }
                }
            }
        }
        queue.remove(done);
    }

    private long onError(TrackingApi.ApiException e, List<Map<String, Object>> batch, long now) {
        lastResult = e.network() ? "network error: " + e.getMessage() : "HTTP " + e.status + " " + e.code;
        switch (e.status) {
            case 401 -> {
                token = null;
                consentSynced = false;
                if (++unauthorized <= 3) {
                    nextAttemptAt = now + 2_000;
                    return 2_000;
                }
                return backoff(now);
            }
            case 403 -> {
                consentSynced = false;                                // consent_required: register it again, then retry
                return backoff(now);
            }
            case 413 -> {
                batchSize = Math.max(1, batchSize / 2);
                nextAttemptAt = now + 1_000;
                return 1_000;
            }
            case 400 -> {
                Set<String> ids = new HashSet<>();
                for (Map<String, Object> ev : batch) {
                    ids.add((String) ev.get("event_id"));
                }
                queue.remove(ids);                                    // an envelope the server refuses can never succeed
                lastResult = "dropped " + ids.size() + " event(s) the server refused (" + e.code + ")";
                nextAttemptAt = now + 1_000;
                return 1_000;
            }
            default -> {
                return backoff(now);
            }
        }
    }

    private long backoff(long now) {
        failures++;
        long d = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS * (1L << Math.min(failures - 1, 16)));
        double jitter = 0.8 + rnd.nextDouble() * 0.4;
        long delay = Math.min(MAX_BACKOFF_MS, (long) (d * jitter));
        nextAttemptAt = now + delay;
        return delay;
    }

    /** Opt-out with server-side deletion of everything this account uploaded. */
    public Map<String, Object> requestDeletion(long now) throws Exception {
        blockedReason = null;
        ensureToken(now);
        Map<String, Object> r = api.setConsent(token, "opted_out", true);
        consentSynced = false;
        return r;
    }

    /** Tells the server uploads stopped (opt-out without deleting). Best effort. */
    public void notifyOptOut(long now) {
        try {
            ensureToken(now);
            api.setConsent(token, "opted_out", false);
        } catch (Exception ignored) {
            // the server also refuses nothing new once the mod stops sending; this just records the choice
        }
        consentSynced = false;
    }

    public void resetAuth() {
        token = null;
        consentSynced = false;
        blockedReason = null;
        failures = 0;
        nextAttemptAt = 0;
    }

    public String lastResult() {
        return lastResult;
    }

    public String blockedReason() {
        return blockedReason;
    }

    public long accepted() {
        return accepted;
    }

    public long duplicates() {
        return duplicates;
    }

    public long rejected() {
        return rejected;
    }

    public String lastRejectReason() {
        return lastRejectReason;
    }

    public long lastSuccessAt() {
        return lastSuccessAt;
    }

    public int failures() {
        return failures;
    }
}
