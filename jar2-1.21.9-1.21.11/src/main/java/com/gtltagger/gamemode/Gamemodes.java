package com.gtltagger.gamemode;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Gamemode registry + keyword detection.
 *
 * {@link #CORE} is the fixed set of kits that ship with a bundled icon
 * (and a glyph in assets/gtltagger/font/icons.json). Every OTHER
 * gamemode the Global Tierlist API returns is discovered at runtime
 * (see {@link #registerDiscovered}) and becomes usable everywhere -
 * TAB, nametags, HUD, search, settings cyclers, kit detection - just
 * without a custom icon (the tier text is shown on its own).
 *
 * Kit detection ({@link #detectIn}) is keyword based: every gamemode has a
 * list of aliases (e.g. NethPot -> "neth pot", "netherite pot", "npot", ...)
 * and the LONGEST alias found as a whole word in the text wins. Text is
 * normalised first (formatting codes stripped, punctuation -> spaces,
 * lower-cased), so "&lt;&lt; Netherite-Pot &gt;&gt;" and "§aNETH POT" both match.
 *
 * Use {@link #all()} for the full, current list; never cache it.
 */
public final class Gamemodes {

    /** Kits with a bundled icon, in cycle order. Do not mutate. */
    public static final List<String> CORE = List.of(
            "NethPot", "Pot", "Crystal", "Sword", "UHC", "Axe", "SMP", "Mace");

    /** This mod's core name -> the API's name (API's "Diapot" is this mod's "Pot"). */
    private static final Map<String, String> CORE_TO_API = Map.of(
            "NethPot", "Nethpot",
            "Pot", "Diapot",
            "Crystal", "Crystal",
            "Sword", "Sword",
            "UHC", "Uhc",
            "Axe", "Axe",
            "SMP", "Smp",
            "Mace", "Mace");

    /** Keywords for the core kits. Normalised (lower-case words) on first use. */
    private static final Map<String, List<String>> CORE_ALIASES = new HashMap<>();

    /** Keywords for well-known non-core modes, keyed by the squashed lower-case mode name. */
    private static final Map<String, List<String>> EXTRA_ALIASES = new HashMap<>();

    static {
        CORE_ALIASES.put("NethPot", List.of(
                "nethpot", "neth pot", "nethpots", "neth pots", "nethop", "neth op", "nethpvp", "neth pvp",
                "nether pot", "nether pots", "netherite pot", "netherite pots", "netherite potion",
                "netherite potions", "netherite potion pvp", "netherite pvp", "netherite op", "nether op",
                "npot", "n pot", "nethpotion", "neth potion", "nethpot pvp", "nethpot kit", "neth kit",
                "nethered", "neth"));
        CORE_ALIASES.put("Pot", List.of(
                "pot", "pots", "pot pvp", "potpvp", "pot kit", "potion", "potions", "potion pvp", "potionpvp",
                "diapot", "dia pot", "diapots", "dia pots", "diapot pvp", "diamond pot", "diamond pots",
                "diamondpot", "diamond potion", "diamond potions", "diamond potion pvp", "dpot", "d pot",
                "diapvp", "dia pvp", "diamond pvp", "diamond op", "dia op", "diaop"));
        CORE_ALIASES.put("Crystal", List.of(
                "crystal", "crystals", "crystal pvp", "crystalpvp", "crystal kit", "crystal fight",
                "cpvp", "c pvp", "cry pvp", "crypvp", "end crystal", "end crystals", "endcrystal",
                "endcrystals", "crystal ffa", "crystal duels"));
        CORE_ALIASES.put("Sword", List.of(
                "sword", "swords", "sword pvp", "swordpvp", "sword kit", "sword fight", "swordfight",
                "sword only", "diamond sword", "dia sword", "sword ffa", "sword duels"));
        CORE_ALIASES.put("UHC", List.of(
                "uhc", "uhc pvp", "uhcpvp", "uhc kit", "uhc ffa", "uhc run", "uhc meetup", "uhcmeetup",
                "ultra hardcore", "ultrahardcore", "ultra hardcore pvp"));
        CORE_ALIASES.put("Axe", List.of(
                "axe", "axes", "axe pvp", "axepvp", "axe kit", "axe fight", "axe shield", "axeshield",
                "axe and shield", "axe n shield", "shield axe", "axe ffa", "axe duels"));
        CORE_ALIASES.put("SMP", List.of(
                "smp", "smp kit", "smp pvp", "smppvp", "smp ffa", "smp duels", "survival smp",
                "survival multiplayer", "dia smp", "diasmp", "neth smp", "nethsmp", "netherite smp"));
        CORE_ALIASES.put("Mace", List.of(
                "mace", "maces", "mace pvp", "macepvp", "mace kit", "mace fight", "mace ffa", "mace duels"));

        // Server-style prefixes: "modern_neth", "modern_nethpot", "classic_crystal", "legacy_sword", ...
        // Each keyword also gets a prefixed and a squashed-prefixed form ("modern neth pot", "modernnethpot").
        String[] prefixes = {"modern", "classic", "legacy", "new", "old", "ranked"};
        for (Map.Entry<String, List<String>> e : new ArrayList<>(CORE_ALIASES.entrySet())) {
            List<String> expanded = new ArrayList<>(e.getValue());
            for (String alias : e.getValue()) {
                for (String prefix : prefixes) {
                    expanded.add(prefix + " " + alias);
                    expanded.add(prefix + alias.replace(" ", ""));
                }
            }
            CORE_ALIASES.put(e.getKey(), List.copyOf(expanded));
        }

        EXTRA_ALIASES.put("vanilla", List.of("vanilla", "vanilla pvp", "vanilla kit", "vpvp"));
        EXTRA_ALIASES.put("bow", List.of("bow", "bow pvp", "bowpvp", "bow fight", "archery"));
        EXTRA_ALIASES.put("elytra", List.of("elytra", "elytra pvp", "elytra fight", "elytra duels"));
        EXTRA_ALIASES.put("trident", List.of("trident", "tridents", "trident pvp", "trident fight"));
        EXTRA_ALIASES.put("spear", List.of("spear", "spears", "spear pvp", "spear fight"));
        EXTRA_ALIASES.put("cart", List.of("cart", "cart pvp", "cartpvp", "cart kit", "tnt cart"));
        EXTRA_ALIASES.put("gapple", List.of("gapple", "gapples", "gapple pvp", "gap pvp", "god apple"));
        EXTRA_ALIASES.put("nodebuff", List.of("nodebuff", "no debuff", "nodebuff pvp", "no debuff pvp"));
        EXTRA_ALIASES.put("debuff", List.of("debuff", "debuff pvp"));
        EXTRA_ALIASES.put("builduhc", List.of("builduhc", "build uhc", "build uhc pvp"));
        EXTRA_ALIASES.put("sumo", List.of("sumo", "sumo pvp", "sumo duels", "sumo fight"));
        EXTRA_ALIASES.put("boxing", List.of("boxing", "boxing pvp", "boxing duels"));
        EXTRA_ALIASES.put("combo", List.of("combo", "combo pvp", "combo duels"));
        EXTRA_ALIASES.put("bedwars", List.of("bedwars", "bed wars", "bw", "bedwars pvp"));
        EXTRA_ALIASES.put("skywars", List.of("skywars", "sky wars"));
        EXTRA_ALIASES.put("classic", List.of("classic", "classic pvp", "classic duels"));
        EXTRA_ALIASES.put("creeper", List.of("creeper", "creeper pvp"));
        EXTRA_ALIASES.put("hg", List.of("hg", "hunger games", "hungergames"));
        EXTRA_ALIASES.put("lifesteal", List.of("lifesteal", "life steal", "lifesteal smp"));
        EXTRA_ALIASES.put("overall", List.of("overall"));
    }

    /** Extra gamemodes seen from the API, display name -> API name. Sorted, case-insensitive. */
    private static final Map<String, String> EXTRA_TO_API =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Squashed (letters+digits only, lower-case) alias or API name -> core kit, so API spelling variants still get their icon. */
    private static final Map<String, String> SQUASH_TO_CORE = new HashMap<>();

    /** Normalised alias lists per display name (built lazily, see {@link #aliasesFor}). */
    private static final Map<String, List<String>> ALIAS_CACHE = new ConcurrentHashMap<>();

    static {
        for (Map.Entry<String, List<String>> e : CORE_ALIASES.entrySet()) {
            SQUASH_TO_CORE.put(squash(e.getKey()), e.getKey());
            SQUASH_TO_CORE.put(squash(CORE_TO_API.get(e.getKey())), e.getKey());
            for (String alias : e.getValue()) {
                SQUASH_TO_CORE.putIfAbsent(squash(alias), e.getKey());
            }
        }
        // Single bare words that are ambiguous as mode NAMES (fine as detection keywords) stay out of the name map.
        SQUASH_TO_CORE.remove("neth");
        SQUASH_TO_CORE.remove("potion");
        SQUASH_TO_CORE.remove("potions");
    }

    private static volatile List<String> allCache = CORE;

    private Gamemodes() {
    }

    /** Every known gamemode: {@link #CORE} first, then discovered ones alphabetically. */
    public static List<String> all() {
        return allCache;
    }

    /** Maps an API gamemode name to this mod's display name (core name if known, else the API name itself). */
    public static String fromApiName(String apiName) {
        if (apiName == null) {
            return null;
        }
        String trimmed = apiName.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        for (Map.Entry<String, String> e : CORE_TO_API.entrySet()) {
            if (e.getValue().equalsIgnoreCase(trimmed) || e.getKey().equalsIgnoreCase(trimmed)) {
                return e.getKey();
            }
        }
        // Spelling variants ("Netherite Pot", "Diamond Pot", "Crystal PvP", ...) still get the core kit + icon.
        String core = SQUASH_TO_CORE.get(squash(trimmed));
        if (core != null) {
            return core;
        }
        return trimmed;
    }

    /** Maps a display name back to the API's name. */
    public static String toApiName(String display) {
        String core = CORE_TO_API.get(display);
        if (core != null) {
            return core;
        }
        return EXTRA_TO_API.getOrDefault(display, display);
    }

    /**
     * Records every gamemode seen in an API response so non-core ones
     * show up in {@link #all()}. Safe to call from the refresh thread.
     */
    public static void registerDiscovered(Collection<String> displayNames) {
        boolean changed = false;
        for (String name : displayNames) {
            if (name != null && !CORE.contains(name) && EXTRA_TO_API.putIfAbsent(name, name) == null) {
                changed = true;
            }
        }
        if (changed) {
            TreeSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            sorted.addAll(EXTRA_TO_API.keySet());
            List<String> list = new ArrayList<>(CORE);
            list.addAll(sorted);
            allCache = List.copyOf(list);
        }
    }

    /** Returns the next gamemode after {@code current} in {@link #all()} order. */
    public static String next(String current) {
        List<String> list = all();
        int idx = list.indexOf(current);
        if (idx < 0) {
            return list.get(0);
        }
        return list.get((idx + 1) % list.size());
    }

    public static boolean isKnown(String gamemode) {
        return gamemode != null && all().contains(gamemode);
    }

    /**
     * Chat-text icon token for this kit, e.g. "NethPot" -> "nethpoticon".
     * Unknown kits fall back to the generic "icon".
     */
    public static String iconToken(String kit) {
        if (kit == null || !isKnown(kit)) {
            return "icon";
        }
        return kit.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "") + "icon";
    }

    // ------------------------------------------------------------------
    // Keyword detection
    // ------------------------------------------------------------------

    /**
     * Finds which known gamemode {@code rawText} talks about, or null. The
     * longest matching keyword wins (so "netherite pot" beats "pot"); on a
     * tie the one appearing first in the text wins.
     */
    public static String detectIn(String rawText) {
        if (rawText == null || rawText.isBlank()) {
            return null;
        }
        String text = normalize(rawText);
        if (text.length() < 3) {
            return null;
        }
        text = " " + text + " ";

        String best = null;
        int bestLen = -1;
        int bestPos = Integer.MAX_VALUE;
        for (String mode : all()) {
            for (String alias : aliasesFor(mode)) {
                int pos = text.indexOf(" " + alias + " ");
                if (pos < 0) {
                    continue;
                }
                int len = alias.length();
                if (len > bestLen || (len == bestLen && pos < bestPos)) {
                    best = mode;
                    bestLen = len;
                    bestPos = pos;
                }
            }
        }
        return best;
    }

    /** All normalised keywords for {@code mode}: curated aliases plus the name itself in every common spelling. */
    public static List<String> aliasesFor(String mode) {
        return ALIAS_CACHE.computeIfAbsent(mode, Gamemodes::buildAliases);
    }

    private static List<String> buildAliases(String mode) {
        Set<String> out = new LinkedHashSet<>();
        List<String> curated = CORE_ALIASES.get(mode);
        if (curated == null) {
            curated = EXTRA_ALIASES.get(squash(mode));
        }
        if (curated != null) {
            for (String alias : curated) {
                out.add(normalize(alias));
            }
        }
        // The mode's own name: as typed, split on camelCase ("BuildUHC" -> "build uhc"), and squashed.
        out.add(normalize(mode));
        out.add(normalize(mode.replaceAll("([a-z0-9])([A-Z])", "$1 $2")));
        out.add(squash(mode));
        out.removeIf(s -> s.length() < 2);
        return List.copyOf(out);
    }

    /** Strips formatting codes, lower-cases, and turns every run of non letter/digit characters into one space. */
    static String normalize(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("(?i)§[0-9a-fk-or]", " ");
        StringBuilder sb = new StringBuilder(t.length());
        boolean space = true;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(Character.toLowerCase(c));
                space = false;
            } else if (!space) {
                sb.append(' ');
                space = true;
            }
        }
        return sb.toString().trim();
    }

    private static String squash(String s) {
        return normalize(s).replace(" ", "");
    }
}
