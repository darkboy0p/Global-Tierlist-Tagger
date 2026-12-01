package com.gtltagger.data;

import com.gtltagger.GTLTaggerMod;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * In-memory tier database, populated entirely from the GlobalTierlist
 * API (https://globaltierlist-api.vercel.app/api/players) - this mod
 * no longer reads a local config/gtltagger/players.json file.
 *
 * A background refresh is kicked off immediately on {@link #load()}
 * and repeats every {@link #REFRESH_INTERVAL_MINUTES} (2) minutes. If a
 * refresh fails (offline, API down, bad response), the previous
 * successful snapshot is kept rather than cleared, so a transient
 * outage doesn't blank out tier lookups mid-session - check the log
 * for warnings if data looks stale.
 */
public class TierDatabase {

    private static final long REFRESH_INTERVAL_MINUTES = 2;

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(daemonThreadFactory());

    private static final Pattern NAME_TOKEN = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private static volatile Map<String, Map<String, TierEntry>> data = new HashMap<>();
    private static volatile long lastRefreshMillis = 0L;
    private static volatile boolean lastRefreshOk = true;
    private static final AtomicBoolean scheduled = new AtomicBoolean(false);

    private TierDatabase() {
    }

    /**
     * Triggers an immediate refresh from the API and, the first time
     * this is called, schedules the periodic background refresh.
     * Safe to call repeatedly (e.g. from "/gtltagger reload") - it
     * never blocks the calling thread.
     */
    public static void load() {
        if (scheduled.compareAndSet(false, true)) {
            // Show tags immediately from the last good download while the live refresh runs.
            EXECUTOR.execute(TierDatabase::loadCacheOnce);
            EXECUTOR.scheduleWithFixedDelay(
                    TierDatabase::refreshOnce, 0, REFRESH_INTERVAL_MINUTES, TimeUnit.MINUTES);
        } else {
            EXECUTOR.execute(TierDatabase::refreshOnce);
        }
    }

    /**
     * Like {@link #load()}, but runs {@code onDone} (with whether the
     * refresh succeeded) once it completes. {@code onDone} is called
     * from the background thread - hop back to the client thread
     * yourself if you touch client state from it.
     */
    public static void reload(Consumer<Boolean> onDone) {
        EXECUTOR.execute(() -> onDone.accept(refreshOnce()));
    }

    private static void loadCacheOnce() {
        Roster.loadCache();
        if (!data.isEmpty()) {
            return;
        }
        Map<String, Map<String, TierEntry>> cached = GlobalTierlistApi.loadCache();
        if (cached != null && !cached.isEmpty() && data.isEmpty()) {
            data = cached;
            GTLTaggerMod.LOGGER.info("GTLTagger: loaded {} player(s) from the local cache", cached.size());
        }
    }

    private static boolean refreshOnce() {
        try {
            Map<String, Map<String, TierEntry>> fetched = GlobalTierlistApi.fetchAll();
            data = fetched;
            lastRefreshMillis = System.currentTimeMillis();
            lastRefreshOk = true;
            Roster.refreshIfDue();
            GTLTaggerMod.LOGGER.info("GTLTagger: refreshed tier data for {} player(s) from GlobalTierlist API",
                    fetched.size());
            return true;
        } catch (Exception e) {
            GTLTaggerMod.LOGGER.warn("GTLTagger: failed to refresh tier data from GlobalTierlist API, "
                    + "keeping previous data", e);
            lastRefreshOk = false;
            if (data.isEmpty()) {
                // Nothing to show yet: do not wait for the next scheduled run, try again shortly.
                EXECUTOR.schedule(TierDatabase::refreshOnce, 20, TimeUnit.SECONDS);
            }
            return false;
        }
    }

    private static ThreadFactory daemonThreadFactory() {
        return runnable -> {
            Thread thread = new Thread(runnable, "gtltagger-tier-refresh");
            thread.setDaemon(true);
            return thread;
        };
    }

    /** Returns the entry for {@code ign} + {@code gamemode}, or null if untested. */
    public static TierEntry get(String ign, String gamemode) {
        if (ign == null || gamemode == null) return null;
        Map<String, TierEntry> modes = data.get(ign);
        if (modes == null) return null;
        return modes.get(gamemode);
    }

    /** All gamemodes this player has been tested in (empty if none/unknown player). */
    public static Map<String, TierEntry> getAll(String ign) {
        if (ign == null) return Map.of();
        return data.getOrDefault(ign, Map.of());
    }

    /**
     * Player-name suggestions for the search box: names starting with
     * {@code query} first (alphabetical), then names merely containing
     * it, up to {@code limit}. Case-insensitive. Reads the in-memory
     * snapshot only, so it is cheap enough to call on every keystroke.
     */
    public static java.util.List<String> suggest(String query, int limit) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (query == null || query.isBlank() || limit <= 0) {
            return out;
        }
        String q = query.trim().toLowerCase(java.util.Locale.ROOT);
        Map<String, Map<String, TierEntry>> snapshot = data;
        java.util.List<String> contains = new java.util.ArrayList<>();
        for (String name : snapshot.keySet()) {
            String lower = name.toLowerCase(java.util.Locale.ROOT);
            if (lower.startsWith(q)) {
                out.add(name);
                if (out.size() >= limit) {
                    return out;
                }
            } else if (contains.size() < limit && lower.contains(q)) {
                contains.add(name);
            }
        }
        for (String name : contains) {
            if (out.size() >= limit) {
                break;
            }
            out.add(name);
        }
        return out;
    }

    /**
     * Finds the database name for a player. Tries, in order: the profile name as given, the same name without
     * Bedrock/nick prefixes (".Steve" from Geyser, "*Steve", "~Steve"), then - if {@code useDisplay} - the words of
     * the text the server shows for the player (TAB entry such as "[VIP] Steve"), last match first since the real
     * name usually comes after the rank. Returns null if the player is not on the Global Tierlist.
     */
    public static String findName(String ign, String displayText, boolean useDisplay) {
        Map<String, Map<String, TierEntry>> snapshot = data;
        if (snapshot.isEmpty()) {
            return null;
        }
        if (ign != null && !ign.isEmpty()) {
            if (snapshot.containsKey(ign)) {
                return ign;
            }
            String stripped = stripName(ign);
            if (!stripped.isEmpty() && snapshot.containsKey(stripped)) {
                return stripped;
            }
        }
        if (useDisplay && displayText != null && displayText.length() >= 3) {
            String found = null;
            Matcher m = NAME_TOKEN.matcher(displayText);
            while (m.find()) {
                if (snapshot.containsKey(m.group())) {
                    found = m.group();
                }
            }
            return found;
        }
        return null;
    }

    static String stripName(String name) {
        String s = name.replaceAll("(?i)\u00a7[0-9a-fk-or]", "").trim();
        int i = 0;
        while (i < s.length() && (s.charAt(i) == '.' || s.charAt(i) == '*' || s.charAt(i) == '+' || s.charAt(i) == '~')) {
            i++;
        }
        return s.substring(i);
    }

    /** When tier data was last downloaded successfully (epoch millis), or 0 if only the cache/nothing has loaded. */
    public static long lastRefreshMillis() {
        return lastRefreshMillis;
    }

    /** False if the most recent refresh attempt failed (data shown is then the previous snapshot or the cache). */
    public static boolean lastRefreshOk() {
        return lastRefreshOk;
    }

    /** One-line human summary for "/gtltagger status": player count, data age, whether the last refresh worked. */
    public static String statusLine() {
        int n = data.size();
        if (n == 0) {
            return lastRefreshOk ? "Tier data: still loading..." : "Tier data: NOT loaded (API unreachable, no saved copy)";
        }
        String age = lastRefreshMillis == 0L ? "from saved copy"
                : "updated " + Math.max(0, (System.currentTimeMillis() - lastRefreshMillis) / 1000) + "s ago";
        return "Tier data: " + n + " players, " + age + (lastRefreshOk ? "" : " (last refresh failed, using older data)");
    }

    /** True once at least one successful refresh has populated the database. */
    public static boolean hasData() {
        return !data.isEmpty();
    }

    /** Number of players currently loaded. */
    public static int playerCount() {
        return data.size();
    }

    /** The canonical (API-cased) spelling of {@code ign}, or null if the player isn't loaded. */
    public static String canonicalName(String ign) {
        if (ign == null) return null;
        Map<String, Map<String, TierEntry>> snapshot = data;
        if (snapshot instanceof java.util.TreeMap<String, Map<String, TierEntry>> tree) {
            java.util.Map.Entry<String, Map<String, TierEntry>> e = tree.ceilingEntry(ign);
            if (e != null && e.getKey().equalsIgnoreCase(ign)) {
                return e.getKey();
            }
        }
        return null;
    }
}
