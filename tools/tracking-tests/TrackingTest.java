import com.gtltagger.data.TierDatabase;
import com.gtltagger.data.TierEntry;
import com.gtltagger.tracking.*;
import com.gtltagger.tracking.CombatTracker.Conf;
import com.gtltagger.tracking.CombatTracker.Who;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.*;
import java.util.*;

public class TrackingTest {
    static int fail = 0, pass = 0;
    static void check(boolean ok, String label) { if (ok) pass++; else { fail++; System.out.println("FAIL " + label); } }
    static void eq(Object got, Object want, String label) { boolean ok = Objects.equals(got, want); if (!ok) { fail++; System.out.println("FAIL " + label + " -> " + got + " (wanted " + want + ")"); } else pass++; }

    static final String ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb",
            CARL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc", DAN = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
    static final Who me = new Who(ME, "Alice"), bob = new Who(BOB, "Bob"), carl = new Who(CARL, "Carl"), dan = new Who(DAN, "Dan");
    static final long T0 = Date.parse("Mon, 30 Nov 2026 12:00:00 GMT");
    static int idSeq = 0;
    static final List<Map<String, Object>> ALL_EVENTS = new ArrayList<>();

    static class TestEnv implements CombatTracker.Env {
        long now = T0; String gm = "Crystal"; String sid = "00000000-0000-4000-8000-0000000000aa";
        public long nowMs() { return now; }
        public String gamemode() { return gm; }
        public TierRef tier(Who w, String g) { return w.uuid().equals(BOB) ? new TierRef("LT3", "ranked") : w.uuid().equals(ME) ? new TierRef("HT1", "ranked") : TierRef.UNKNOWN; }
        public String sessionId() { return sid; }
        public String newId() { return String.format("00000000-0000-4000-8000-%012d", ++idSeq); }
    }
    static class Rec implements CombatTracker.Sink {
        final List<Map<String, Object>> ev = new ArrayList<>();
        public void emit(Map<String, Object> e) { ev.add(e); ALL_EVENTS.add(e); }
        List<String> types() { List<String> t = new ArrayList<>(); for (var e : ev) t.add((String) e.get("type")); return t; }
        Map<String, Object> first(String type) { for (var e : ev) if (type.equals(e.get("type"))) return e; return null; }
    }
    @SuppressWarnings("unchecked") static Map<String, Object> m(Object o) { return (Map<String, Object>) o; }

    // ---------------------------------------------------------------- combat
    static void combat() {
        // 1. kill named by the death message: encounter, fight_started, kill (DETECTED), fight_ended (win, complete)
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onSeen(bob, T0); t.onDamage(me, bob, false, T0 + 5000); t.onDamage(bob, me, false, T0 + 7000);
          t.onDeath(bob, me, Conf.DETECTED, "client:death_message", T0 + 9000); t.tick(T0 + 9000); t.tick(T0 + 11000);
          eq(r.types(), List.of("encounter", "fight_started", "kill", "fight_ended"), "kill: event sequence");
          var kill = r.first("kill"); eq(kill.get("confidence"), "DETECTED", "kill via message DETECTED"); eq(kill.get("source"), "client:death_message", "kill source");
          eq(m(m(kill.get("victim")).get("tier")).get("tier"), "LT3", "victim tier snapshot at event time");
          var end = m(r.first("fight_ended").get("fight")); eq(end.get("result"), "win", "fight result win"); eq(end.get("observed_coverage"), "complete", "coverage complete");
          eq(end.get("duration_reliable"), true, "duration reliable"); eq(end.get("duration_ms"), 4000L, "duration = start..death"); eq(end.get("winner_uuid"), ME, "winner");
          eq(((List<?>) end.get("event_ids")).size(), 2, "fight lists its event ids (start + kill)"); }

        // 2. heuristic-only kill is INFERRED and gives NO winner
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onSeen(bob, T0); t.onDamage(me, bob, false, T0 + 5000);
          t.onDeath(bob, null, Conf.INFERRED, "client:death_state", T0 + 7000); t.tick(T0 + 9000);
          var kill = r.first("kill"); check(kill != null, "inferred kill emitted"); eq(kill.get("confidence"), "INFERRED", "heuristic kill INFERRED"); eq(kill.get("source"), "client:swing_proximity", "heuristic source");
          eq(m(r.first("fight_ended").get("fight")).get("result"), "unknown", "inferred kill: no winner claimed"); }

        // 3. victim disappears: nothing inferred; fight times out as partial with no winner/duration
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDamage(me, bob, false, T0); t.tick(T0 + 5000); t.tick(T0 + 20000);
          check(r.first("kill") == null && r.first("death") == null, "no kill/death invented when the player merely disappears");
          var f = m(r.first("fight_ended").get("fight")); eq(f.get("ended_by"), "timeout", "ended by timeout"); eq(f.get("observed_coverage"), "partial", "partial coverage");
          eq(f.get("duration_ms"), null, "no duration claimed"); eq(f.get("winner_uuid"), null, "no winner claimed"); eq(f.get("result"), "unknown", "unknown result"); }

        // 4. other players' deaths and fights are ignored (privacy + no fabrication)
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDamage(bob, carl, false, T0); t.onDeath(carl, bob, Conf.DETECTED, "client:death_message", T0 + 1000); t.onDeath(carl, null, Conf.INFERRED, "client:death_state", T0 + 1000); t.tick(T0 + 5000); t.tick(T0 + 30000);
          eq(r.ev.size(), 0, "third-party fight/death records nothing"); }

        // 5. own death: two signals (state, then message) merge into ONE death event with killer
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onSeen(bob, T0); t.onDamage(bob, me, false, T0 + 4000);
          t.onDeath(me, null, Conf.DETECTED, "client:death_state", T0 + 6000); t.onDeath(me, bob, Conf.DETECTED, "client:death_message", T0 + 6400); t.tick(T0 + 8000);
          long deaths = r.types().stream().filter("death"::equals).count(); eq(deaths, 1L, "two death signals = one event");
          var d = r.first("death"); eq(m(d.get("killer")).get("uuid"), BOB, "killer from message"); eq(d.get("confidence"), "DETECTED", "death w/ message DETECTED");
          var f = m(r.first("fight_ended").get("fight")); eq(f.get("result"), "loss", "loss"); eq(f.get("winner_uuid"), BOB, "winner = killer"); }

        // 6. own death with no killer information stays killer-less (DETECTED death, unknown opponent)
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDeath(me, null, Conf.DETECTED, "client:death_state", T0); t.tick(T0 + 3000);
          var d = r.first("death"); check(d != null && !d.containsKey("killer"), "unknown killer is not invented"); eq(d.get("confidence"), "DETECTED", "own death is directly observed"); }

        // 7. own death + recent hit by exactly the opponent in the fight but no message: killer is a labelled INFERRED guess
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onSeen(bob, T0); t.onDamage(bob, me, false, T0 + 4000); t.onDeath(me, null, Conf.DETECTED, "client:death_state", T0 + 6000); t.tick(T0 + 8000);
          var d = r.first("death"); eq(d.get("confidence"), "INFERRED", "guessed killer => INFERRED"); eq(d.get("source"), "client:last_damager", "last damager source");
          eq(m(r.first("fight_ended").get("fight")).get("result"), "unknown", "no winner from a guess"); }

        // 8. three participants -> one fight, no winner
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onSeen(bob, T0); t.onSeen(carl, T0); t.onDamage(me, bob, false, T0 + 3000); t.onDamage(carl, me, false, T0 + 4000);
          eq(t.activeParticipants().size(), 3, "three participants in one fight");
          t.onDeath(bob, me, Conf.DETECTED, "client:death_message", T0 + 6000); t.tick(T0 + 8000);
          eq(r.types().stream().filter("fight_started"::equals).count(), 1L, "single fight session");
          eq(m(r.first("fight_ended").get("fight")).get("result"), "unknown", "multi-party result not claimed");
          eq(((List<?>) r.first("fight_ended").get("participants")).size(), 3, "all participants listed"); }

        // 9. encounter cooldown: same opponent in a second fight within 30 min is not re-announced
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDamage(me, bob, false, T0); t.tick(T0 + 20000); t.onDamage(me, bob, false, T0 + 60000); t.tick(T0 + 90000);
          eq(r.types().stream().filter("encounter"::equals).count(), 1L, "encounter rate-limited per opponent");
          eq(r.types().stream().filter("fight_started"::equals).count(), 2L, "but both fights are recorded"); }

        // 10. unknown gamemode stays null (never guessed); events carry session id
        { TestEnv env = new TestEnv(); env.gm = null; Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDamage(me, bob, false, T0); eq(r.first("fight_started").get("gamemode"), null, "unknown gamemode stays null"); eq(r.first("fight_started").get("session_id"), env.sid, "session id attached"); }

        // 11. disconnect ends an open fight as 'disconnect' (partial)
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null);
          t.onDamage(me, bob, false, T0); t.onDisconnect(T0 + 3000);
          var f = m(r.first("fight_ended").get("fight")); eq(f.get("ended_by"), "disconnect", "ended by disconnect"); eq(f.get("observed_coverage"), "partial", "disconnect = partial"); }

        // 12. VERIFIED is never produced
        check(ALL_EVENTS.stream().noneMatch(e -> "VERIFIED".equals(e.get("confidence"))), "client never emits VERIFIED");
    }

    // ---------------------------------------------------------------- tick observer
    static void ticks() {
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null); TickObserver o = new TickObserver(t);
          long now = T0;
          var self = new TickObserver.Snap(ME, "Alice", false, 0, false, 0);
          var bobIdle = new TickObserver.Snap(BOB, "Bob", false, 0, false, 3);
          o.onTick(self, List.of(bobIdle), now); now += 3000;
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(bobIdle), now); now += 50;
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 3)), now);
          check(t.fightActive() && t.activeParticipants().contains(BOB), "swing + opponent just hurt in reach => inferred hit");
          eq(r.first("fight_started").get("confidence"), "INFERRED", "tick-derived hits are INFERRED");
          // death state transition -> kill (inferred)
          now += 1000; o.onTick(self, List.of(new TickObserver.Snap(BOB, "Bob", true, 0, false, 3)), now); now += 2000; o.onTick(self, List.of(new TickObserver.Snap(BOB, "Bob", true, 0, false, 3)), now);
          check(r.first("kill") != null && "INFERRED".equals(r.first("kill").get("confidence")), "death state after our hit => INFERRED kill"); }
        // ambiguity: two swingers when we get hurt => no attribution (no fabrication)
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null); TickObserver o = new TickObserver(t);
          long now = T0;
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, true, 3), new TickObserver.Snap(CARL, "Carl", false, 0, true, 4)), now); now += 50;
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 10, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, true, 3), new TickObserver.Snap(CARL, "Carl", false, 0, true, 4)), now);
          check(!t.fightActive() && r.ev.isEmpty(), "ambiguous attacker => nothing recorded"); }
        // first sight of an already-hurt player is not a fresh hit
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null); TickObserver o = new TickObserver(t);
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 3)), T0);
          check(!t.fightActive(), "first sight of hurt player is not counted"); }
        // far away player does not count
        { TestEnv env = new TestEnv(); Rec r = new Rec(); CombatTracker t = new CombatTracker(me, env, r, null); TickObserver o = new TickObserver(t);
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, false, 30)), T0);
          o.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 30)), T0 + 50);
          check(!t.fightActive(), "out-of-reach hurt is not attributed to us"); }
    }

    // ---------------------------------------------------------------- sessions
    static void sessions() throws IOException {
        Path dir = Files.createTempDirectory("trk-sess");
        Rec r = new Rec();
        SessionTracker s = new SessionTracker(dir.resolve("open.json"), r);
        s.start(T0); s.heartbeat(T0 + 61_000); s.end(T0 + 120_000, "disconnect");
        eq(r.types(), List.of("session_started", "session_ended"), "session events");
        var end = m(r.first("session_ended").get("session")); eq(end.get("duration_ms"), 120_000L, "observed duration"); eq(end.get("duration_reliable"), true, "disconnect duration reliable");
        check(!Files.exists(dir.resolve("open.json")), "open-session marker removed on clean end");
        // crash: marker left behind -> closed with unknown reason and NO duration
        Rec r2 = new Rec(); SessionTracker s2 = new SessionTracker(dir.resolve("open.json"), r2); s2.start(T0 + 200_000); s2.heartbeat(T0 + 270_000);
        Rec r3 = new Rec(); new SessionTracker(dir.resolve("open.json"), r3).recoverFromCrash(T0 + 900_000);
        var rec = m(r3.first("session_ended").get("session")); eq(rec.get("end_reason"), "unknown", "crashed session closed as unknown"); eq(rec.get("duration_reliable"), false, "no duration claimed for crashed session");
        check(!rec.containsKey("duration_ms"), "crash recovery sends no duration");
        eq(rec.get("session_id"), s2.currentId(), "same session id");
        Rec r4 = new Rec(); new SessionTracker(dir.resolve("open.json"), r4).recoverFromCrash(T0); eq(r4.ev.size(), 0, "recovery runs once");
    }

    // ---------------------------------------------------------------- queue
    static Map<String, Object> ev(int i) { Map<String, Object> e = new LinkedHashMap<>(); e.put("event_id", String.format("00000000-0000-4000-8000-%012d", 5000 + i)); e.put("type", "sync"); e.put("n", (long) i); e.put("text", "q\"uote\\ \n ünïcode ✓"); return e; }
    static void queue() throws IOException {
        Path dir = Files.createTempDirectory("trk-q"); Path f = dir.resolve("q.jsonl");
        EventQueue q = new EventQueue(f, 100, 1_000_000);
        for (int i = 0; i < 5; i++) q.append(ev(i));
        q.append(ev(2)); eq(q.size(), 5, "duplicate event id not queued twice");
        EventQueue reopened = new EventQueue(f, 100, 1_000_000);
        eq(reopened.size(), 5, "queue survives restart"); eq(reopened.peek(2).size(), 2, "peek n"); eq(reopened.peek(1).get(0).get("text"), "q\"uote\\ \n ünïcode ✓", "content round-trips");
        reopened.remove(Set.of((String) ev(0).get("event_id"), (String) ev(1).get("event_id")));
        eq(new EventQueue(f, 100, 1_000_000).size(), 3, "removal persisted");
        // corrupt line + truncated line skipped, rest intact
        Files.writeString(f, Files.readString(f) + "{not json\n{\"event_id\": \"x\"\n", java.nio.charset.StandardCharsets.UTF_8, StandardOpenOption.TRUNCATE_EXISTING);
        EventQueue c = new EventQueue(f, 100, 1_000_000); eq(c.size(), 3, "corrupt lines skipped"); eq(c.corruptSkipped(), 2, "corrupt lines counted");
        // size limits drop OLDEST and count them
        EventQueue small = new EventQueue(dir.resolve("small.jsonl"), 3, 1_000_000);
        for (int i = 0; i < 6; i++) small.append(ev(i));
        eq(small.size(), 3, "max events enforced"); eq(small.dropped(), 3L, "dropped counted");
        eq(small.peek(1).get(0).get("event_id"), ev(3).get("event_id"), "oldest dropped first");
        eq(new EventQueue(dir.resolve("small.jsonl"), 3, 1_000_000).size(), 3, "limit persisted");
        EventQueue bytes = new EventQueue(dir.resolve("bytes.jsonl"), 1000, 400);
        for (int i = 0; i < 10; i++) bytes.append(ev(i)); check(bytes.size() < 10 && bytes.dropped() > 0, "max bytes enforced");
        // export + clear
        Path ex = c.export(dir.resolve("export.json")); check(MiniJson.parse(Files.readString(ex)) instanceof List, "export is a JSON array");
        c.clear(); eq(new EventQueue(f, 100, 1_000_000).size(), 0, "clear persisted");
    }

    // ---------------------------------------------------------------- upload worker
    static class Server implements HttpTransport {
        final List<String> log = new ArrayList<>(); final List<Integer> batchSizes = new ArrayList<>(); final Deque<Object> script = new ArrayDeque<>(); int eventCalls = 0; final Set<String> seen = new HashSet<>();
        public Response send(String method, String url, String bearer, String modToken, String body, int timeoutMs) throws IOException {
            String path = url.substring(url.indexOf("/api/tracking/") + 14); log.add(method + " " + path);
            Object next = script.peek();
            if (next instanceof IOException ex) { script.poll(); throw ex; }
            if (next instanceof Response r && (path.equals("events") || next.toString().contains("any"))) { script.poll(); if (path.equals("events")) batchSizes.add(((List<?>) MiniJson.parseObject(body).get("events")).size()); return r; }
            switch (path) {
                case "auth/issue": return new Response(200, "{\"token\":\"tok" + log.size() + "\",\"expires_at\":\"" + java.time.Instant.ofEpochMilli(T0 + 86_400_000L) + "\"}");
                case "consent": return new Response(200, "{\"status\":\"opted_in\"}");
                case "events": { eventCalls++; Map<String, Object> b = MiniJson.parseObject(body); batchSizes.add(((List<?>) b.get("events")).size()); List<Object> res = new ArrayList<>();
                    for (Object o : (List<?>) b.get("events")) { String id = (String) m(o).get("event_id"); res.add(Map.of("status", seen.add(id) ? "accepted" : "duplicate", "event_id", id)); }
                    return new Response(200, MiniJson.write(Map.of("results", res))); }
                default: return new Response(404, "{\"error\":\"not_found\"}");
            }
        }
    }
    static class Joiner implements SessionJoiner { String uuid = ME; int joins = 0; public String uuid() { return uuid; } public String name() { return "Alice"; } public void join(String s) { joins++; } }
    static class Allow implements UploadWorker.Settings { boolean on = true; public boolean uploadsAllowed() { return on; } public String modVersion() { return "1.4.0"; } }

    static void worker() throws IOException {
        Path dir = Files.createTempDirectory("trk-w");
        // happy path
        { EventQueue q = new EventQueue(dir.resolve("a.jsonl"), 1000, 1_000_000); for (int i = 0; i < 120; i++) q.append(ev(i));
          Server sv = new Server(); Joiner j = new Joiner(); Allow al = new Allow(); UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), j, al, new Random(1));
          long now = T0; int guard = 0; while (q.size() > 0 && guard++ < 20) { long d = w.step(now); now += Math.max(d, 1); }
          eq(q.size(), 0, "all events uploaded in batches"); eq(sv.eventCalls, 3, "120 events = 3 batches of <=50"); eq(w.accepted(), 120L, "accepted counted"); eq(j.joins, 0, "no Mojang session join required");
          check(sv.log.indexOf("POST auth/issue") >= 0 && sv.log.indexOf("POST auth/issue") < sv.log.indexOf("POST consent") && sv.log.indexOf("POST consent") < sv.log.indexOf("POST events"), "order: automatic token issue, consent, events"); }
        // disabled: no network at all
        { EventQueue q = new EventQueue(dir.resolve("b.jsonl"), 1000, 1_000_000); q.append(ev(1)); Server sv = new Server(); Allow al = new Allow(); al.on = false;
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), al, new Random(1)); w.step(T0); eq(sv.log.size(), 0, "tracking disabled => zero network calls"); eq(q.size(), 1, "disabled => events kept locally"); }
        // network outage: exponential backoff, nothing lost; recovery resets backoff and uploads
        { EventQueue q = new EventQueue(dir.resolve("c.jsonl"), 1000, 1_000_000); for (int i = 0; i < 3; i++) q.append(ev(i)); Server sv = new Server();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(7));
          long now = T0; List<Long> delays = new ArrayList<>();
          for (int i = 0; i < 6; i++) { sv.script.add(new IOException("offline")); long d = w.step(now); delays.add(d); now += d; }
          check(delays.get(0) >= 4000 && delays.get(0) <= 6000, "first backoff ~5s (was " + delays.get(0) + ")"); check(delays.get(1) >= 8000 && delays.get(1) <= 12000, "second ~10s");
          check(delays.get(2) >= 16000 && delays.get(2) <= 24000, "third ~20s"); check(delays.get(5) >= 128_000 && delays.get(5) <= 192_000, "sixth ~160s");
          eq(q.size(), 3, "outage loses no events"); eq(w.failures(), 6, "failures counted");
          long d = w.step(now); now += d; d = w.step(now); eq(q.size(), 0, "uploads after network recovery"); eq(w.failures(), 0, "backoff reset on success");
          // cap at 15 minutes
          EventQueue q2 = new EventQueue(dir.resolve("c2.jsonl"), 1000, 1_000_000); q2.append(ev(9)); Server s2 = new Server(); UploadWorker w2 = new UploadWorker(q2, new TrackingApi(null, s2), new Joiner(), new Allow(), new Random(3)); long n2 = T0; long last = 0;
          for (int i = 0; i < 30; i++) { s2.script.add(new IOException("x")); last = w2.step(n2); n2 += last; } check(last <= 15 * 60_000L, "backoff capped at 15 min"); }
        // restart recovery: queue on disk is picked up by a brand-new queue/worker instance
        { Path f = dir.resolve("d.jsonl"); EventQueue q = new EventQueue(f, 1000, 1_000_000); for (int i = 0; i < 4; i++) q.append(ev(i)); Server down = new Server(); down.script.add(new IOException("offline"));
          new UploadWorker(q, new TrackingApi(null, down), new Joiner(), new Allow(), new Random(1)).step(T0);
          EventQueue after = new EventQueue(f, 1000, 1_000_000); eq(after.size(), 4, "events survive game restart"); Server up = new Server();
          UploadWorker w = new UploadWorker(after, new TrackingApi(null, up), new Joiner(), new Allow(), new Random(1)); long now = T0 + 1000; for (int i = 0; i < 5 && after.size() > 0; i++) now += Math.max(w.step(now), 1);
          eq(after.size(), 0, "uploaded after restart"); }
        // events are removed ONLY when acknowledged
        { EventQueue q = new EventQueue(dir.resolve("e.jsonl"), 1000, 1_000_000); for (int i = 0; i < 3; i++) q.append(ev(i)); Server sv = new Server();
          String partial = "{\"results\":[{\"status\":\"accepted\",\"event_id\":\"" + ev(0).get("event_id") + "\"},{\"status\":\"rejected\",\"reason\":\"bad_gamemode\",\"event_id\":\"" + ev(1).get("event_id") + "\"}]}";
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(1)); sv.script.add(new HttpTransport.Response(200, partial));
          // auth/consent calls come first; script entry is consumed by the events call
          w.step(T0);
          eq(q.size(), 1, "unacknowledged event stays queued"); eq(q.peek(1).get(0).get("event_id"), ev(2).get("event_id"), "the un-acked event is the one kept"); eq(w.rejected(), 1L, "rejection counted"); eq(w.lastRejectReason(), "bad_gamemode", "rejection reason kept"); }
        // duplicates are acknowledged (removed) too
        { EventQueue q = new EventQueue(dir.resolve("f.jsonl"), 1000, 1_000_000); q.append(ev(0)); Server sv = new Server(); sv.seen.add((String) ev(0).get("event_id"));
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(1)); w.step(T0); eq(q.size(), 0, "duplicate ack removes event"); eq(w.duplicates(), 1L, "duplicate counted"); }
        // error handling matrix
        { EventQueue q = new EventQueue(dir.resolve("g.jsonl"), 1000, 1_000_000); for (int i = 0; i < 8; i++) q.append(ev(i)); Server sv = new Server(); Joiner j = new Joiner();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), j, new Allow(), new Random(2)); long now = T0;
          sv.script.add(new HttpTransport.Response(401, "{\"error\":\"unauthorized\"}")); long d = w.step(now); eq(d, 2000L, "401 -> quick re-auth"); now += d; w.step(now); check(sv.log.stream().filter(x -> x.equals("POST auth/issue")).count() >= 2, "re-issued token after 401"); eq(q.size(), 0, "uploaded after re-auth"); }
        { EventQueue q = new EventQueue(dir.resolve("h.jsonl"), 1000, 1_000_000); for (int i = 0; i < 60; i++) q.append(ev(i)); Server sv = new Server();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(2)); sv.script.add(new HttpTransport.Response(413, "{\"error\":\"batch_too_large\"}")); long d = w.step(T0); eq(d, 1000L, "413 retries quickly"); w.step(T0 + d);
          eq(sv.batchSizes, List.of(50, 25), "after 413 the batch size is halved (50 -> 25)"); eq(q.size(), 35, "no events lost on 413"); }
        { EventQueue q = new EventQueue(dir.resolve("i.jsonl"), 1000, 1_000_000); q.append(ev(0)); Server sv = new Server();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(2)); sv.script.add(new HttpTransport.Response(400, "{\"error\":\"bad_batch\"}")); long d = w.step(T0);
          eq(q.size(), 0, "400 (poison batch) is dropped, not retried forever"); check(w.lastResult().contains("dropped"), "400 reported"); }
        { EventQueue q = new EventQueue(dir.resolve("j.jsonl"), 1000, 1_000_000); q.append(ev(0)); Server sv = new Server();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(2)); sv.script.add(new HttpTransport.Response(429, "{\"error\":\"rate_limited\"}")); long d = w.step(T0);
          check(d >= 4000, "429 backs off"); eq(q.size(), 1, "429 keeps events"); }
        { EventQueue q = new EventQueue(dir.resolve("k.jsonl"), 1000, 1_000_000); q.append(ev(0)); Server sv = new Server();
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(2)); sv.script.add(new HttpTransport.Response(503, "{\"error\":\"tracking_not_initialized\"}")); long d = w.step(T0);
          check(d >= 4000, "503 backs off"); eq(q.size(), 1, "503 keeps events"); }
        // cracked / offline account: accepted automatically without player-side verification
        { EventQueue q = new EventQueue(dir.resolve("l.jsonl"), 1000, 1_000_000); q.append(ev(0)); Server sv = new Server(); Joiner j = new Joiner(); j.uuid = "eeeeeeee-eeee-3eee-8eee-eeeeeeeeeeee";
          UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), j, new Allow(), new Random(2)); w.step(T0);
          check(sv.log.contains("POST auth/issue"), "offline UUID: automatic token issue");
          check(sv.log.contains("POST events"), "offline UUID: events uploaded");
          check(w.blockedReason() == null, "offline UUID is not blocked"); }
        // deletion request
        { EventQueue q = new EventQueue(dir.resolve("m.jsonl"), 1000, 1_000_000); Server sv = new Server(); UploadWorker w = new UploadWorker(q, new TrackingApi(null, sv), new Joiner(), new Allow(), new Random(2));
          try { w.requestDeletion(T0); } catch (Exception e) { fail++; System.out.println("FAIL deletion " + e); } check(sv.log.contains("POST consent"), "deletion request calls consent endpoint"); }
    }

    // ---------------------------------------------------------------- json + tiers
    @SuppressWarnings("unchecked")
    static void misc() throws Exception {
        Map<String, Object> o = new LinkedHashMap<>(); o.put("a", 1L); o.put("b", List.of(1L, 2.5, "x", true, false)); o.put("c", null); o.put("d", Map.of("k", "é\u0001\t"));
        Map<String, Object> back = MiniJson.parseObject(MiniJson.write(o)); eq(back.get("a"), 1L, "json long"); eq(back.get("b"), List.of(1L, 2.5, "x", true, false), "json array"); check(back.containsKey("c") && back.get("c") == null, "json null"); eq(m(back.get("d")).get("k"), "é\u0001\t", "json escapes");
        boolean threw = false; try { MiniJson.parse("{\"a\":"); } catch (IllegalArgumentException e) { threw = true; } check(threw, "malformed json rejected");

        Field f = TierDatabase.class.getDeclaredField("data"); f.setAccessible(true);
        f.set(null, new HashMap<String, Map<String, TierEntry>>());
        eq(TierRef.forPlayer("Bob", "Crystal").status(), "unavailable", "tier data not loaded => unavailable (not invented)");
        Map<String, Map<String, TierEntry>> db = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        db.put("Bob", new HashMap<>(Map.of("Crystal", new TierEntry("ht1", null), "Sword", new TierEntry("Verified", null))));
        f.set(null, db);
        eq(TierRef.forPlayer("Bob", "Crystal"), new TierRef("HT1", "ranked"), "ranked tier normalised");
        eq(TierRef.forPlayer("Bob", "Sword").status(), "unranked", "no tier number => unranked");
        eq(TierRef.forPlayer("Bob", "Mace").status(), "untested", "on the list but not tested in that mode => untested");
        eq(TierRef.forPlayer("Zed", "Crystal").status(), "unknown", "not in tier data => unknown");
        eq(TierRef.forPlayer("Bob", null).status(), "unknown", "unknown gamemode => unknown");
    }

    public static void main(String[] a) throws Exception {
        combat(); ticks(); sessions(); queue(); worker(); misc();
        Files.writeString(Path.of(System.getProperty("java.io.tmpdir"), "gtltagger-test-events-" + System.nanoTime() + ".json"), MiniJson.write(ALL_EVENTS));
        System.out.println("passed=" + pass + " failed=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
