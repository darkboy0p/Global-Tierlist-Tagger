package com.gtltagger.tracking;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Derives combat observations from per-tick snapshots of nearby players (hurt state, swing state, death state, distance).
 * These are HEURISTICS, so every attribution made here is INFERRED. An ambiguous situation (several possible attackers)
 * produces NO attribution rather than a guess.
 */
public final class TickObserver {

    public record Snap(String uuid, String name, boolean dead, int hurtTime, boolean swinging, double distance) {
        CombatTracker.Who who() {
            return new CombatTracker.Who(uuid, name);
        }
    }

    private static final long SWING_MEMORY_MS = 450;
    private static final double REACH_ON_THEM = 6.5;
    private static final double REACH_ON_US = 7.0;

    private final CombatTracker tracker;
    private final Map<String, Integer> prevHurt = new HashMap<>();
    private final Map<String, Boolean> prevDead = new HashMap<>();
    private final Map<String, Long> lastSwing = new HashMap<>();

    public TickObserver(CombatTracker tracker) {
        this.tracker = tracker;
    }

    public void onTick(Snap self, List<Snap> others, long t) {
        if (self == null) {
            return;
        }
        if (self.swinging()) {
            lastSwing.put(self.uuid(), t);
        }
        for (Snap o : others) {
            tracker.onSeen(o.who(), t);
            if (o.swinging()) {
                lastSwing.put(o.uuid(), t);
            }
        }

        // We hit someone: they just became "hurt" while we were swinging and they are within reach.
        boolean weSwung = t - lastSwing.getOrDefault(self.uuid(), Long.MIN_VALUE / 2) <= SWING_MEMORY_MS;
        Snap victim = null;
        int candidates = 0;
        for (Snap o : others) {
            if (!o.dead() && justHurt(o) && weSwung && o.distance() <= REACH_ON_THEM) {
                victim = o;
                candidates++;
            }
        }
        if (candidates == 1) {
            tracker.onDamage(self.who(), victim.who(), false, t);
        }

        // Someone hit us: we just became hurt and exactly one nearby player swung recently.
        if (!self.dead() && justHurt(self)) {
            Snap attacker = null;
            int swingers = 0;
            for (Snap o : others) {
                if (!o.dead() && o.distance() <= REACH_ON_US
                        && t - lastSwing.getOrDefault(o.uuid(), Long.MIN_VALUE / 2) <= SWING_MEMORY_MS) {
                    attacker = o;
                    swingers++;
                }
            }
            if (swingers == 1) {
                tracker.onDamage(attacker.who(), self.who(), false, t);
            }
        }

        // Deaths (state transitions only).
        if (self.dead() && !prevDead.getOrDefault(self.uuid(), false)) {
            tracker.onDeath(self.who(), null, CombatTracker.Conf.DETECTED, "client:death_state", t);
        }
        for (Snap o : others) {
            if (o.dead() && !prevDead.getOrDefault(o.uuid(), false)) {
                tracker.onDeath(o.who(), null, CombatTracker.Conf.INFERRED, "client:death_state", t);
            }
        }

        prevHurt.put(self.uuid(), self.hurtTime());
        prevDead.put(self.uuid(), self.dead());
        for (Snap o : others) {
            prevHurt.put(o.uuid(), o.hurtTime());
            prevDead.put(o.uuid(), o.dead());
        }
        if (prevHurt.size() > 256) {
            prevHurt.clear();
            prevDead.clear();
            lastSwing.clear();
        }
        tracker.tick(t);
    }

    private boolean justHurt(Snap s) {
        // First sight of a player never counts as a fresh hit (no previous value to compare with).
        return s.hurtTime() > 0 && prevHurt.containsKey(s.uuid()) && prevHurt.get(s.uuid()) == 0;
    }
}
