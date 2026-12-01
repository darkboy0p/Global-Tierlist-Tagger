package com.gtltagger.tracking;

import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.tracking.CombatTracker.Who;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

public class ServiceTest {
    static int fail = 0, pass = 0;
    static void check(boolean ok, String label) { if (ok) pass++; else { fail++; System.out.println("FAIL " + label); } }
    static final String ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";

    static class Server implements HttpTransport {
        final List<String> calls = new CopyOnWriteArrayList<>();
        final List<Map<String, Object>> received = new CopyOnWriteArrayList<>();
        final List<String> consentBodies = new CopyOnWriteArrayList<>();
        boolean missingModToken = false;
        @SuppressWarnings("unchecked")
        public Response send(String method, String url, String bearer, String modToken, String body, int t) throws IOException {
            if (modToken == null || modToken.isBlank()) missingModToken = true;
            String path = url.substring(url.indexOf("/api/tracking/") + 14); calls.add(path);
            switch (path) {
                case "auth/issue": return new Response(200, "{\"token\":\"tok\",\"expires_at\":\"" + java.time.Instant.now().plusSeconds(86400) + "\"}");
                case "consent": consentBodies.add(body); return new Response(200, "{\"status\":\"ok\",\"deleted\":{\"events\":3}}");
                case "events": { List<Object> res = new ArrayList<>(); for (Object o : (List<?>) MiniJson.parseObject(body).get("events")) { Map<String, Object> e = (Map<String, Object>) o; received.add(e); res.add(Map.of("status", "accepted", "event_id", e.get("event_id"))); }
                    return new Response(200, MiniJson.write(Map.of("results", res))); }
                default: return new Response(404, "{}");
            }
        }
    }

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("trk-svc");
        GTLTaggerConfig cfg = new GTLTaggerConfig();
        check(!cfg.trackingEnabled && cfg.trackingConsentVersion == 0, "tracking is OFF by default (no consent)");
        Server sv = new Server(); List<String> said = new CopyOnWriteArrayList<>();
        Who me = new Who(ME, "Alice"), bob = new Who(BOB, "Bob");
        SessionJoiner joiner = new SessionJoiner() { public String uuid() { return ME; } public String name() { return "Alice"; } public void join(String s) { } };
        TrackingService svc = TrackingService.get();
        svc.init(dir, cfg, joiner, new TrackingService.Platform() {
            public String modVersion() { return "1.4.0"; } public String mcVersion() { return "1.21.4"; } public Who currentSelf() { return me; } public void say(String l) { said.add(l); } }, sv);

        // 1. disabled: observations are ignored, nothing is written, nothing is sent
        long t = System.currentTimeMillis();
        svc.onJoin(me, t);
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, false, 3)), t);
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 3)), t + 50);
        svc.onDeathMessage(me, bob, t + 100); svc.onTick(new TickObserver.Snap(ME, "Alice", true, 0, false, 0), List.of(), t + 3000);
        svc.onDisconnect(t + 4000);
        Thread.sleep(400);
        check(!svc.active(), "not active before opt-in");
        check(!Files.exists(dir.resolve("gtltagger-tracking-queue.jsonl")) || Files.readString(dir.resolve("gtltagger-tracking-queue.jsonl")).isBlank(), "disabled: nothing recorded locally");
        check(sv.calls.isEmpty(), "disabled: zero network calls");
        check(svc.statusLines().get(0).contains("OFF") && svc.statusLines().get(0).contains("no consent"), "status says OFF / no consent");
        check(!Disclosure.lines().isEmpty() && Disclosure.lines().stream().anyMatch(s -> s.contains("OPT-IN")), "disclosure available");

        // 2. explicit opt-in -> records own events, uploads in the background
        List<String> on = svc.enableConfirmed();
        check(cfg.trackingEnabled && cfg.trackingConsentVersion == TrackingService.POLICY_VERSION && svc.active(), "opt-in activates tracking");
        t = System.currentTimeMillis();
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, false, 3)), t);
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 3)), t + 50);
        svc.onDeathMessage(me, bob, t + 4000);
        svc.onTick(new TickObserver.Snap(ME, "Alice", true, 0, false, 0), List.of(), t + 6000);
        svc.onDisconnect(t + 7000);
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline && !(sv.received.stream().anyMatch(e -> "session_ended".equals(e.get("type"))))) Thread.sleep(200);
        Set<Object> types = new TreeSet<>(); for (var e : sv.received) types.add(e.get("type"));
        check(types.containsAll(List.of("session_started", "session_ended", "fight_started", "encounter")), "uploaded events: " + types);
        check(types.contains("death"), "own death uploaded: " + types);
        check(sv.received.stream().allMatch(e -> e.get("client") instanceof Map<?, ?> c && "1.4.0".equals(c.get("mod_version"))), "client version attached to events");
        check(sv.received.stream().noneMatch(e -> "VERIFIED".equals(e.get("confidence"))), "never VERIFIED");
        check(sv.calls.indexOf("auth/issue") >= 0 && sv.calls.indexOf("consent") > sv.calls.indexOf("auth/issue"), "automatic token issue then consent registered with server");
        check(!sv.missingModToken, "shared mod token attached to every private API request");
        Thread.sleep(600);
        check(svc.statusLines().stream().anyMatch(s -> s.startsWith("Pending local events: 0")), "queue drained after acknowledgement: " + svc.statusLines());

        // 3. disable: stops recording and uploading, keeps nothing new
        int before = sv.received.size();
        svc.disable();
        check(!svc.active() && !cfg.trackingEnabled, "disable turns tracking off");
        t = System.currentTimeMillis(); svc.onJoin(me, t);
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, true, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 0, false, 3)), t);
        svc.onTick(new TickObserver.Snap(ME, "Alice", false, 0, false, 0), List.of(new TickObserver.Snap(BOB, "Bob", false, 10, false, 3)), t + 50);
        svc.onDisconnect(t + 1000); Thread.sleep(2500);
        check(sv.received.size() == before, "after disable no new events are uploaded");
        check(sv.consentBodies.stream().anyMatch(b -> b.contains("opted_out") && !b.contains("delete_data")), "server told about opt-out");

        // 4. queue controls + deletion
        List<String> ex = svc.export(); check(ex.get(0).contains("gtltagger-tracking-export.json"), "export works");
        svc.enableConfirmed(); svc.onJoin(me, System.currentTimeMillis());
        svc.requestDeletion();
        long d2 = System.currentTimeMillis() + 8000; while (System.currentTimeMillis() < d2 && said.isEmpty()) Thread.sleep(100);
        check(sv.consentBodies.stream().anyMatch(b -> b.contains("delete_data")), "deletion request sent to server");
        check(!said.isEmpty() && said.get(0).contains("confirmed by the server"), "user told deletion was confirmed: " + said);
        check(!svc.active() && !cfg.trackingEnabled, "deletion also turns tracking off");
        check(svc.clearQueue().get(0).startsWith("Removed"), "clear works");
        System.out.println("service passed=" + pass + " failed=" + fail);
        System.exit(fail == 0 ? 0 : 1);
    }
}
