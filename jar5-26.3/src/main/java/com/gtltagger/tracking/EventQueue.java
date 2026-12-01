package com.gtltagger.tracking;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistent local event queue (one JSON object per line). Events survive restarts and crashes: an event is written
 * to disk the moment it is queued and only removed after the server acknowledged it.
 * Bounded: when {@code maxEvents} or {@code maxBytes} is exceeded the OLDEST events are dropped (and counted).
 * Corrupt lines are skipped (and counted) instead of breaking the queue.
 */
public final class EventQueue {

    private final Path file;
    private final int maxEvents;
    private final long maxBytes;
    private final LinkedHashMap<String, Map<String, Object>> events = new LinkedHashMap<>();
    private long dropped;
    private int corrupt;

    public EventQueue(Path file, int maxEvents, long maxBytes) {
        this.file = file;
        this.maxEvents = maxEvents;
        this.maxBytes = maxBytes;
        load();
    }

    private void load() {
        try {
            if (!Files.isRegularFile(file)) {
                return;
            }
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                if (line.isBlank()) {
                    continue;
                }
                try {
                    Map<String, Object> e = MiniJson.parseObject(line);
                    Object id = e.get("event_id");
                    if (id instanceof String s) {
                        events.put(s, e);
                    } else {
                        corrupt++;
                    }
                } catch (RuntimeException ex) {
                    corrupt++;
                }
            }
            if (enforceLimits()) {
                rewrite();
            }
        } catch (IOException ignored) {
            // unreadable file: start empty rather than break the game
        }
    }

    public synchronized void append(Map<String, Object> event) {
        String id = (String) event.get("event_id");
        if (id == null || events.containsKey(id)) {
            return;
        }
        events.put(id, event);
        if (enforceLimits()) {
            rewrite();
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, MiniJson.write(event) + "\n", StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // in-memory copy still exists; it is retried on the next rewrite
        }
    }

    private boolean enforceLimits() {
        boolean changed = false;
        while (events.size() > maxEvents) {
            events.remove(events.keySet().iterator().next());
            dropped++;
            changed = true;
        }
        long bytes = 0;
        for (Map<String, Object> e : events.values()) {
            bytes += MiniJson.write(e).length() + 1L;
        }
        while (bytes > maxBytes && !events.isEmpty()) {
            Map<String, Object> first = events.remove(events.keySet().iterator().next());
            bytes -= MiniJson.write(first).length() + 1L;
            dropped++;
            changed = true;
        }
        return changed;
    }

    public synchronized List<Map<String, Object>> peek(int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : events.values()) {
            if (out.size() >= n) {
                break;
            }
            out.add(e);
        }
        return out;
    }

    public synchronized void remove(Set<String> ids) {
        boolean any = false;
        for (String id : ids) {
            any |= events.remove(id) != null;
        }
        if (any) {
            rewrite();
        }
    }

    public synchronized int size() {
        return events.size();
    }

    public synchronized long dropped() {
        return dropped;
    }

    public synchronized int corruptSkipped() {
        return corrupt;
    }

    public synchronized void clear() {
        events.clear();
        rewrite();
    }

    /** Writes the pending events as a pretty JSON array to {@code target} for the user to inspect. */
    public synchronized Path export(Path target) throws IOException {
        Files.createDirectories(target.getParent());
        Files.writeString(target, MiniJson.write(new ArrayList<>(events.values())), StandardCharsets.UTF_8);
        return target;
    }

    private void rewrite() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            StringBuilder sb = new StringBuilder();
            for (Map<String, Object> e : events.values()) {
                sb.append(MiniJson.write(e)).append('\n');
            }
            Files.writeString(tmp, sb.toString(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // best effort; the in-memory queue stays authoritative until the next successful rewrite
        }
    }
}
