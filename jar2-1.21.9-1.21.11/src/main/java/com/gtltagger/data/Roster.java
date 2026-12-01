package com.gtltagger.data;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import com.gtltagger.GTLTaggerMod;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Who is a server booster and who is a certified tester, from two
 * separate API endpoints (different data, different freshness):
 *
 *  - GET /api/boosters  every booster, including ones with no tier yet
 *    (GET /api/players also flags ranked boosters with "is_booster")
 *  - GET /api/testers   every certified tester
 *
 * Refreshed at most every 10 minutes (alongside the tier refresh) and
 * saved to config/gtltagger-roster.json so badges show right at launch.
 * Each endpoint is fetched independently: if one fails, the other still
 * updates and the old data is kept for the failed one.
 */
public final class Roster {

    private static final String BASE = "https://globaltierlist-api.vercel.app/api";
    private static final long REFRESH_MS = 10 * 60_000L;
    private static final Gson GSON = new Gson();

    private static volatile Set<String> boosters = Set.of();
    private static volatile Set<String> testers = Set.of();
    private static volatile long lastRefresh = 0L;

    private Roster() {
    }

    private static class ApiNamed {
        String ign;
    }

    private static class Cache {
        List<String> boosters;
        List<String> testers;
    }

    private static Path cachePath() {
        return FabricLoader.getInstance().getConfigDir().resolve("gtltagger-roster.json");
    }

    /** True if {@code ign} (profile name; Bedrock/nick prefixes ignored) is a server booster. */
    public static boolean isBooster(String ign) {
        return contains(boosters, ign) || contains(GlobalTierlistApi.playerBoosters(), ign);
    }

    /** True if {@code ign} is a certified tester. */
    public static boolean isTester(String ign) {
        return contains(testers, ign);
    }

    /** " | Booster | Tester" for the search screen header, or "" if the player is neither. */
    public static String badgeSuffix(String ign) {
        StringBuilder sb = new StringBuilder();
        if (isBooster(ign)) {
            sb.append(" | Booster");
        }
        if (isTester(ign)) {
            sb.append(" | Tester");
        }
        return sb.toString();
    }

    private static boolean contains(Set<String> set, String ign) {
        if (set.isEmpty() || ign == null || ign.isEmpty()) {
            return false;
        }
        if (set.contains(ign)) {
            return true;
        }
        String stripped = TierDatabase.stripName(ign);
        return !stripped.isEmpty() && set.contains(stripped);
    }

    /** Re-downloads the roster if it is older than 10 minutes (or empty). Runs on the database's worker thread. */
    static void refreshIfDue() {
        long now = System.currentTimeMillis();
        if (now - lastRefresh < REFRESH_MS && !(boosters.isEmpty() && testers.isEmpty())) {
            return;
        }
        boolean any = false;
        try {
            boosters = names(GlobalTierlistApi.get(BASE + "/boosters"));
            any = true;
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.debug("GTLTagger: could not refresh boosters", e);
        }
        try {
            testers = names(GlobalTierlistApi.get(BASE + "/testers"));
            any = true;
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.debug("GTLTagger: could not refresh testers", e);
        }
        if (any) {
            lastRefresh = now;
            writeCache();
        }
    }

    private static Set<String> names(String body) throws IOException {
        List<ApiNamed> list;
        try {
            Type type = new TypeToken<List<ApiNamed>>() {
            }.getType();
            list = GSON.fromJson(body, type);
        } catch (RuntimeException e) {
            throw new IOException("Failed to parse roster response", e);
        }
        Set<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (list != null) {
            for (ApiNamed n : list) {
                if (n != null && n.ign != null && !n.ign.isBlank()) {
                    out.add(n.ign);
                }
            }
        }
        return out;
    }

    static void loadCache() {
        try {
            Path path = cachePath();
            if (!Files.isRegularFile(path)) {
                return;
            }
            Cache cache = GSON.fromJson(Files.readString(path, StandardCharsets.UTF_8), Cache.class);
            if (cache == null) {
                return;
            }
            if (cache.boosters != null && boosters.isEmpty()) {
                Set<String> b = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                b.addAll(cache.boosters);
                boosters = b;
            }
            if (cache.testers != null && testers.isEmpty()) {
                Set<String> t = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                t.addAll(cache.testers);
                testers = t;
            }
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.debug("GTLTagger: could not read roster cache", e);
        }
    }

    private static void writeCache() {
        try {
            Cache cache = new Cache();
            cache.boosters = new ArrayList<>(boosters);
            cache.testers = new ArrayList<>(testers);
            Path path = cachePath();
            Files.createDirectories(path.getParent());
            Files.writeString(path, GSON.toJson(cache), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.debug("GTLTagger: could not write roster cache", e);
        }
    }
}
