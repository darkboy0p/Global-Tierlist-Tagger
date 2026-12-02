package com.gtltagger.data;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import com.gtltagger.GTLTaggerMod;
import com.gtltagger.gamemode.Gamemodes;

import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Fetches player tier data from the GlobalTierlist API
 * (https://globaltierlist-api.vercel.app), replacing the old
 * config/gtltagger/players.json local-file source entirely.
 *
 * See API_DOCUMENTATION.md: GET /api/players returns every ranked
 * player with a "gamemodes" array of {gamemode, rank, peak_tier}.
 * This mod only reads that one bulk endpoint — it's cheaper than one
 * request per player and gives us every gamemode in a single call.
 */
public final class GlobalTierlistApi {

    private static final String PLAYERS_URL = "https://globaltierlist-api.vercel.app/api/players";
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Last good API response, kept on disk so tags work right after launch and while the API is unreachable. */
    private static Path cachePath() {
        return FabricLoader.getInstance().getConfigDir().resolve("gtltagger-cache.json");
    }

    /** Igns the players endpoint flags with "is_booster": true (filled by the last parse). */
    private static volatile java.util.Set<String> playerBoosters = java.util.Set.of();

    private GlobalTierlistApi() {
    }

    static java.util.Set<String> playerBoosters() {
        return playerBoosters;
    }

    /** Plain GET returning the body of a 200 response. Blocks - call off the client thread. */
    static String get(String url) throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .header("User-Agent", "GTLTagger-Fabric")
                .GET()
                .build();
        try {
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IOException("GlobalTierlist API returned HTTP " + response.statusCode() + " for " + url);
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching " + url, e);
        }
    }

    /** One entry of the API's "gamemodes" array for a player. */
    private static class ApiGamemodeEntry {
        String gamemode;
        String rank;
        @SerializedName("peak_tier")
        String peakTier;
    }

    /** One player object from GET /api/players. */
    private static class ApiPlayer {
        String ign;
        @SerializedName("is_booster")
        Boolean isBooster;
        List<ApiGamemodeEntry> gamemodes;
    }

    /**
     * Fetches and parses GET /api/players. Blocks the calling thread on
     * network I/O — callers must run this off the client thread (see
     * {@link TierDatabase}'s scheduled executor).
     *
     * @throws IOException on a network failure, non-200 response, or
     *                      unparsable body.
     */
    static Map<String, Map<String, TierEntry>> fetchAll() throws IOException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(PLAYERS_URL))
                .timeout(Duration.ofSeconds(15))
                .header("Accept", "application/json")
                .header("User-Agent", "GTLTagger-Fabric")
                .GET()
                .build();

        HttpResponse<String> response;
        try {
            response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while fetching " + PLAYERS_URL, e);
        }

        if (response.statusCode() != 200) {
            throw new IOException("GlobalTierlist API returned HTTP " + response.statusCode());
        }

        Map<String, Map<String, TierEntry>> result = parse(response.body());
        writeCache(response.body());
        return result;
    }

    /** Reads the on-disk copy of the last good response, or null if there is none / it is unreadable. */
    static Map<String, Map<String, TierEntry>> loadCache() {
        try {
            Path path = cachePath();
            if (!Files.isRegularFile(path)) {
                return null;
            }
            return parse(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.warn("GTLTagger: could not read tier cache", e);
            return null;
        }
    }

    private static volatile int lastCacheHash = 0;

    private static void writeCache(String body) {
        int hash = body.hashCode();
        if (hash == lastCacheHash) {
            return; // unchanged since the last write
        }
        try {
            Path path = cachePath();
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, body, StandardCharsets.UTF_8);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            lastCacheHash = hash;
        } catch (IOException | RuntimeException e) {
            GTLTaggerMod.LOGGER.debug("GTLTagger: could not write tier cache", e);
        }
    }

    /** Parses a GET /api/players body into ign -> (gamemode -> entry), registering every gamemode it mentions. */
    private static Map<String, Map<String, TierEntry>> parse(String body) throws IOException {
        List<ApiPlayer> players;
        try {
            Type type = new TypeToken<List<ApiPlayer>>() {
            }.getType();
            players = GSON.fromJson(body, type);
        } catch (RuntimeException e) {
            throw new IOException("Failed to parse GlobalTierlist API response", e);
        }

        Map<String, Map<String, TierEntry>> result = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (players == null) {
            return result;
        }

        java.util.Set<String> discovered = new java.util.HashSet<>();
        java.util.Set<String> boosters = new java.util.TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (ApiPlayer player : players) {
            if (player.ign != null && Boolean.TRUE.equals(player.isBooster)) {
                boosters.add(player.ign);
            }
            if (player.ign == null || player.gamemodes == null) {
                continue;
            }
            Map<String, TierEntry> modes = new HashMap<>();
            for (ApiGamemodeEntry entry : player.gamemodes) {
                if (entry.gamemode == null || entry.rank == null) {
                    continue;
                }
                // Every gamemode is kept - core kits map to their familiar
                // names, anything new keeps the API's own name.
                String modName = Gamemodes.fromApiName(entry.gamemode);
                if (modName == null) {
                    continue;
                }
                discovered.add(modName);
                modes.put(modName, new TierEntry(entry.rank, entry.peakTier));
            }
            if (!modes.isEmpty()) {
                result.put(player.ign, modes);
            }
        }
        Gamemodes.registerDiscovered(discovered);
        playerBoosters = boosters;
        return result;
    }
}
