package com.gtltagger.tracking;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns raw observations into tracking events. Pure logic (no Minecraft classes), fully unit-tested.
 *
 * Rules (see TRACKING.md):
 *  - Only events the local player takes part in are produced. Fights/kills between two OTHER players are ignored.
 *  - Nothing is invented. A kill needs the victim's death PLUS either the death message naming us as killer
 *    (DETECTED) or a recent hit by us on that victim (INFERRED). A victim that merely disappears produces nothing.
 *  - A fight is one session; players who join it are added (max 8). A fight is "complete" only if its start and its
 *    end (a death) were both observed; otherwise it is "partial" with no duration and no winner.
 *  - VERIFIED is never produced here (reserved for a trusted server-side source).
 *  - Bystanders are never recorded: an opponent only appears once they actually fight us.
 */
public final class CombatTracker {

    public record Who(String uuid, String name) {
    }

    public enum Conf { DETECTED, INFERRED }

    public interface Sink {
        void emit(Map<String, Object> event);
    }

    public interface Env {
        long nowMs();

        /** The detected gamemode, or null if unknown (never guessed). */
        String gamemode();

        TierRef tier(Who who, String gamemode);

        /** Current session id, or null if no session is open. */
        String sessionId();

        String newId();
    }

    public static final class Params {
        public long fightTimeoutMs = 15_000;
        public long killWindowMs = 6_000;
        public long deathMergeMs = 1_500;
        public long seenBeforeMs = 2_000;
        public long encounterCooldownMs = 30 * 60_000L;
        public int maxParticipants = 8;
    }

    private static final class Hit {
        final long at;
        final Conf conf;

        Hit(long at, Conf conf) {
            this.at = at;
            this.conf = conf;
        }
    }

    private static final class Pending {
        final Who victim;
        Who killer;
        Conf conf;
        String source;
        final long at;

        Pending(Who victim, Who killer, Conf conf, String source, long at) {
            this.victim = victim;
            this.killer = killer;
            this.conf = conf;
            this.source = source;
            this.at = at;
        }
    }

    private static final class Fight {
        final String id;
        final long startMs;
        final boolean startObserved;
        final String gamemode;
        final Map<String, Who> participants = new LinkedHashMap<>();
        final List<String> eventIds = new ArrayList<>();
        final Map<String, Long> kills = new LinkedHashMap<>();
        final Map<String, Long> deaths = new LinkedHashMap<>();
        long lastActivity;
        Conf conf;

        Fight(String id, long startMs, boolean startObserved, String gamemode, Conf conf) {
            this.id = id;
            this.startMs = startMs;
            this.startObserved = startObserved;
            this.gamemode = gamemode;
            this.lastActivity = startMs;
            this.conf = conf;
        }
    }

    private final Who self;
    private final Env env;
    private final Sink sink;
    private final Params p;

    private final Map<String, Long> lastSeen = new HashMap<>();
    private final Map<String, Hit> selfHits = new HashMap<>();
    private final Map<String, Hit> hitsOnSelf = new HashMap<>();
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Map<String, Long> recentDeaths = new HashMap<>();
    private final Map<String, Long> encounterAt = new HashMap<>();
    private Fight fight;

    public CombatTracker(Who self, Env env, Sink sink, Params params) {
        this.self = self;
        this.env = env;
        this.sink = sink;
        this.p = params == null ? new Params() : params;
    }

    private boolean isSelf(Who w) {
        return w != null && self.uuid().equals(w.uuid());
    }

    private static String iso(long ms) {
        return Instant.ofEpochMilli(ms).toString();
    }

    private static Conf min(Conf a, Conf b) {
        return a == Conf.INFERRED || b == Conf.INFERRED ? Conf.INFERRED : Conf.DETECTED;
    }

    // ------------------------------------------------------------------ observations

    /** Only used in memory to decide whether a fight's start was observed. Never uploaded. */
    public void onSeen(Who other, long t) {
        if (other != null && !isSelf(other)) {
            lastSeen.put(other.uuid(), t);
            if (lastSeen.size() > 512) {
                lastSeen.values().removeIf(v -> t - v > 60_000);
            }
        }
    }

    /** A hit between us and someone else. {@code attributed} = attribution is certain (reserved; heuristics pass false). */
    public void onDamage(Who attacker, Who victim, boolean attributed, long t) {
        if (isSelf(attacker) == isSelf(victim)) {
            return;                                   // not about us (or nonsense): ignored by design
        }
        Who opponent = isSelf(attacker) ? victim : attacker;
        Conf conf = attributed ? Conf.DETECTED : Conf.INFERRED;
        closeIfTimedOut(t);
        if (fight == null) {
            Long seen = lastSeen.get(opponent.uuid());
            boolean startObserved = seen != null && t - seen >= p.seenBeforeMs;
            fight = new Fight(env.newId(), t, startObserved, env.gamemode(), conf);
            fight.participants.put(self.uuid(), self);
            join(opponent, conf, t);
            emitFightStarted(conf, t);
        } else {
            fight.conf = min(fight.conf, conf);
            if (!fight.participants.containsKey(opponent.uuid()) && fight.participants.size() < p.maxParticipants) {
                join(opponent, conf, t);
            }
        }
        fight.lastActivity = t;
        (isSelf(attacker) ? selfHits : hitsOnSelf).put(opponent.uuid(), new Hit(t, conf));
    }

    /** A player died. {@code killer} may be null (unknown). */
    public void onDeath(Who victim, Who killer, Conf conf, String source, long t) {
        if (victim == null) {
            return;
        }
        boolean relevant = isSelf(victim) || isSelf(killer)
                || (killer == null && selfHits.containsKey(victim.uuid()));
        if (!relevant) {
            return;                                   // someone else's death: not ours to record
        }
        Pending existing = pending.get(victim.uuid());
        if (existing == null) {
            pending.put(victim.uuid(), new Pending(victim, killer, conf, source, t));
        } else if (existing.killer == null && killer != null) {
            existing.killer = killer;                 // two signals for the same death: keep the one that names a killer
            existing.conf = conf;
            existing.source = source;
        } else if (killer != null && existing.killer != null && conf == Conf.DETECTED && existing.conf == Conf.INFERRED) {
            existing.killer = killer;
            existing.conf = conf;
            existing.source = source;
        }
    }

    public void tick(long t) {
        flushPending(t, false);
        closeIfTimedOut(t);
        if (recentDeaths.size() > 64) {
            recentDeaths.values().removeIf(v -> t - v > 30_000);
        }
    }

    public void onDisconnect(long t) {
        flushPending(t, true);
        if (fight != null) {
            closeFight(t, "disconnect", null, null, null);
        }
        selfHits.clear();
        hitsOnSelf.clear();
        lastSeen.clear();
    }

    // ------------------------------------------------------------------ internals

    private void join(Who opponent, Conf conf, long t) {
        fight.participants.put(opponent.uuid(), opponent);
        Long last = encounterAt.get(opponent.uuid());
        if (last == null || t - last >= p.encounterCooldownMs) {
            encounterAt.put(opponent.uuid(), t);
            String gm = fight.gamemode != null ? fight.gamemode : env.gamemode();
            Map<String, Object> e = base("encounter", conf, "client:fight_tracker", gm, t);
            e.put("participants", List.of(identity(self, gm), identity(opponent, gm)));
            sink.emit(e);
        }
    }

    private Map<String, Object> base(String type, Conf conf, String source, String gamemode, long t) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("event_id", env.newId());
        e.put("type", type);
        e.put("occurred_at", iso(t));
        e.put("confidence", conf.name());
        e.put("source", source);
        e.put("gamemode", gamemode);
        String sid = env.sessionId();
        if (sid != null) {
            e.put("session_id", sid);
        }
        return e;
    }

    private Map<String, Object> identity(Who w, String gamemode) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", w.uuid());
        m.put("name", w.name());
        m.put("tier", env.tier(w, gamemode).toMap());
        return m;
    }

    private void emitFightStarted(Conf conf, long t) {
        List<Object> parts = new ArrayList<>();
        for (Who w : fight.participants.values()) {
            parts.add(identity(w, fight.gamemode));
        }
        Map<String, Object> e = base("fight_started", conf, "client:fight_tracker", fight.gamemode, t);
        e.put("fight_id", fight.id);
        e.put("participants", parts);
        fight.eventIds.add((String) e.get("event_id"));
        sink.emit(e);
    }

    private void closeIfTimedOut(long t) {
        if (fight != null && t - fight.lastActivity >= p.fightTimeoutMs) {
            closeFight(fight.lastActivity, "timeout", null, null, null);
        }
    }

    private void flushPending(long t, boolean force) {
        if (pending.isEmpty()) {
            return;
        }
        List<Pending> due = new ArrayList<>();
        for (Pending d : pending.values()) {
            if (force || t - d.at >= p.deathMergeMs) {
                due.add(d);
            }
        }
        for (Pending d : due) {
            pending.remove(d.victim.uuid());
            finalizeDeath(d, t);
        }
    }

    private void finalizeDeath(Pending d, long t) {
        Long recent = recentDeaths.get(d.victim.uuid());
        if (recent != null && t - recent < 5_000) {
            return;                                   // already recorded
        }
        String gm = fight != null && fight.gamemode != null ? fight.gamemode : env.gamemode();
        Map<String, Object> event;
        Who killer = d.killer;
        Conf conf = d.conf;
        String source = d.source;

        if (isSelf(d.victim)) {
            if (killer == null) {
                Who guess = lastAttackerOnSelf(d.at);
                if (guess != null) {
                    killer = guess;
                    conf = Conf.INFERRED;
                    source = "client:last_damager";
                } else {
                    conf = Conf.DETECTED;             // our own death is directly observed; the killer simply stays unknown
                }
            }
            event = base("death", conf, source, gm, d.at);
            event.put("victim", identity(self, gm));
            if (killer != null) {
                event.put("killer", identity(killer, gm));
            }
        } else {
            Hit hit = selfHits.get(d.victim.uuid());
            boolean namedUs = isSelf(killer);
            boolean recentHit = hit != null && d.at - hit.at <= p.killWindowMs;
            if (!namedUs && !recentHit) {
                return;                               // no evidence it was us: record nothing
            }
            if (namedUs) {
                conf = Conf.DETECTED;
                source = "client:death_message";
            } else {
                conf = Conf.INFERRED;                 // death state + a recent hit by us; attribution not certain
                source = "client:swing_proximity";
            }
            event = base("kill", conf, source, gm, d.at);
            event.put("killer", identity(self, gm));
            event.put("victim", identity(d.victim, gm));
            killer = self;
        }
        recentDeaths.put(d.victim.uuid(), d.at);
        if (fight != null) {
            event.put("fight_id", fight.id);
            fight.eventIds.add((String) event.get("event_id"));
            if (killer != null) {
                fight.kills.merge(killer.uuid(), 1L, Long::sum);
            }
            fight.deaths.merge(d.victim.uuid(), 1L, Long::sum);
            fight.conf = min(fight.conf, conf);
        }
        sink.emit(event);

        if (fight != null && fight.participants.containsKey(d.victim.uuid())) {
            closeFight(d.at, "death", d.victim, killer, event);
        }
    }

    private Who lastAttackerOnSelf(long at) {
        Who best = null;
        long bestAt = Long.MIN_VALUE;
        for (Map.Entry<String, Hit> e : hitsOnSelf.entrySet()) {
            if (at - e.getValue().at <= p.killWindowMs && e.getValue().at > bestAt) {
                Who w = fight != null ? fight.participants.get(e.getKey()) : null;
                if (w != null) {
                    best = w;
                    bestAt = e.getValue().at;
                }
            }
        }
        return best;
    }

    private void closeFight(long endMs, String endedBy, Who victim, Who killer, Map<String, Object> deathEvent) {
        Fight f = fight;
        fight = null;
        boolean complete = f.startObserved && "death".equals(endedBy);

        String winner = null;
        String loser = null;
        String result = "unknown";
        boolean inferredDeath = deathEvent != null && "INFERRED".equals(deathEvent.get("confidence"));
        if ("death".equals(endedBy) && f.participants.size() == 2 && victim != null && !inferredDeath) {
            // Only a 1v1 fight whose end we saw, with a named killer who is the other participant, has a reliable winner.
            if (killer != null && f.participants.containsKey(killer.uuid()) && !killer.uuid().equals(victim.uuid())) {
                winner = killer.uuid();
                loser = victim.uuid();
                result = isSelf(killer) ? "win" : (isSelf(victim) ? "loss" : "unknown");
                if ("unknown".equals(result)) {
                    winner = null;
                    loser = null;
                }
            }
        }
        List<Object> parts = new ArrayList<>();
        for (Who w : f.participants.values()) {
            parts.add(identity(w, f.gamemode));
        }
        Map<String, Object> fight = new LinkedHashMap<>();
        fight.put("started_at", iso(f.startMs));
        fight.put("ended_at", iso(endMs));
        fight.put("duration_ms", complete ? endMs - f.startMs : null);
        fight.put("duration_reliable", complete);
        fight.put("winner_uuid", winner);
        fight.put("loser_uuid", loser);
        fight.put("result", result);
        fight.put("observed_coverage", complete ? "complete" : "partial");
        fight.put("ended_by", endedBy);
        fight.put("event_ids", new ArrayList<>(f.eventIds));
        fight.put("kills", new LinkedHashMap<>(f.kills));
        fight.put("deaths", new LinkedHashMap<>(f.deaths));

        Map<String, Object> e = base("fight_ended", f.conf, "client:fight_tracker", f.gamemode, endMs);
        e.put("fight_id", f.id);
        e.put("participants", parts);
        e.put("fight", fight);
        sink.emit(e);
        selfHits.clear();
        hitsOnSelf.clear();
    }

    /** Test/diagnostic helper. */
    public boolean fightActive() {
        return fight != null;
    }

    public Set<String> activeParticipants() {
        return fight == null ? Set.of() : new LinkedHashSet<>(fight.participants.keySet());
    }
}
