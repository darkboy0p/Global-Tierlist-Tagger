package com.gtltagger.tracking;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Observed play sessions: one per connection the mod saw from join to disconnect. This is OBSERVED activity, not
 * the player's real playtime. A session whose end the mod never saw (crash/kill) is closed at the next launch with
 * end_reason "unknown" and NO duration claimed.
 */
public final class SessionTracker {

    private static final long HEARTBEAT_MS = 60_000;

    private final Path openFile;
    private final CombatTracker.Sink sink;
    private String sessionId;
    private long startedAt;
    private long lastBeat;

    public SessionTracker(Path openFile, CombatTracker.Sink sink) {
        this.openFile = openFile;
        this.sink = sink;
    }

    public String currentId() {
        return sessionId;
    }

    public void start(long t) {
        if (sessionId != null) {
            return;
        }
        sessionId = UUID.randomUUID().toString();
        startedAt = t;
        lastBeat = t;
        writeOpen(t);
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("session_id", sessionId);
        s.put("started_at", Instant.ofEpochMilli(t).toString());
        sink.emit(event("session_started", t, s));
    }

    public void heartbeat(long t) {
        if (sessionId != null && t - lastBeat >= HEARTBEAT_MS) {
            lastBeat = t;
            writeOpen(t);
        }
    }

    public void end(long t, String reason) {
        if (sessionId == null) {
            return;
        }
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("session_id", sessionId);
        s.put("started_at", Instant.ofEpochMilli(startedAt).toString());
        s.put("ended_at", Instant.ofEpochMilli(t).toString());
        s.put("duration_ms", Math.max(0, t - startedAt));
        s.put("duration_reliable", true);                  // we observed both the join and the disconnect
        s.put("end_reason", reason);
        sink.emit(event("session_ended", t, s));
        sessionId = null;
        deleteOpen();
    }

    /** Forgets the open session WITHOUT emitting anything (used when the user turns tracking off mid-session). */
    public void discard() {
        sessionId = null;
        deleteOpen();
    }

    /** Call once at startup: closes a session left open by a crash. No duration is claimed for it. */
    public void recoverFromCrash(long now) {
        try {
            if (!Files.isRegularFile(openFile)) {
                return;
            }
            Map<String, Object> o = MiniJson.parseObject(Files.readString(openFile, StandardCharsets.UTF_8));
            String id = (String) o.get("session_id");
            long started = ((Number) o.get("started_at")).longValue();
            long last = ((Number) o.get("last_seen")).longValue();
            if (id != null && last >= started) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("session_id", id);
                s.put("started_at", Instant.ofEpochMilli(started).toString());
                s.put("ended_at", Instant.ofEpochMilli(last).toString());
                s.put("duration_reliable", false);
                s.put("end_reason", "unknown");
                sink.emit(event("session_ended", last, s));
            }
        } catch (IOException | RuntimeException ignored) {
            // unreadable marker: nothing can be claimed about it
        } finally {
            deleteOpen();
        }
    }

    private Map<String, Object> event(String type, long t, Map<String, Object> session) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("event_id", UUID.randomUUID().toString());
        e.put("type", type);
        e.put("occurred_at", Instant.ofEpochMilli(t).toString());
        e.put("confidence", "DETECTED");
        e.put("source", "client:connection");
        e.put("gamemode", null);
        e.put("session_id", session.get("session_id"));
        e.put("session", session);
        return e;
    }

    private void writeOpen(long t) {
        try {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("session_id", sessionId);
            o.put("started_at", startedAt);
            o.put("last_seen", t);
            Files.createDirectories(openFile.getParent());
            Path tmp = openFile.resolveSibling(openFile.getFileName() + ".tmp");
            Files.writeString(tmp, MiniJson.write(o), StandardCharsets.UTF_8);
            Files.move(tmp, openFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // best effort: only affects crash recovery
        }
    }

    private void deleteOpen() {
        try {
            Files.deleteIfExists(openFile);
        } catch (IOException ignored) {
            // best effort
        }
    }
}
