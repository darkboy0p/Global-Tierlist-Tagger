package com.gtltagger.tag;

import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.data.TierDatabase;
import com.gtltagger.data.TierEntry;
import com.gtltagger.detect.KitDetector;
import com.gtltagger.gamemode.Gamemodes;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Resolves which gamemode + tier to show on each side of a player's
 * TierTag (TAB list, in-world nametag).
 *
 * LEFT is the "what matters right now" slot. In order:
 *  1. the auto-detected kit (if detection is on and the player is ranked in it)
 *  2. Gamemode 1 (if the player is ranked in it)
 *  3. the player's BEST tier in any kit (if "best-tier fallback" is on) -
 *     this is what makes tags show up on servers where kit detection finds
 *     nothing, instead of hiding every player not tested in Gamemode 1
 *  4. "Unranked" (if "show unranked" is on) - the player is on the Global
 *     Tierlist (verified) but has no tier here
 * Players the list has never heard of get no tag at all.
 *
 * RIGHT is the fixed secondary slot: Gamemode 2's tier, shown only when the
 * player is ranked in it and it is not the same kit the left side already
 * shows (no duplicate tags, no double "Unranked").
 */
public final class TierResolver {

    private TierResolver() {
    }

    /** One resolved slot: which gamemode it came from (for the kit icon), and the player's entry for it. */
    public record Resolution(String gamemode, TierEntry entry) {
        /** True when this slot has no tier to show (displayed as "Unranked"). */
        public boolean unranked() {
            return entry == null || !TierText.isRanked(entry.tier);
        }
    }

    private static boolean ranked(TierEntry entry) {
        return entry != null && TierText.isRanked(entry.tier);
    }

    public static Resolution resolveLeft(String ign, GTLTaggerConfig config) {
        return resolveLeft(ign, null, config);
    }

    /**
     * @param displayText the text the game is about to show for this player (TAB entry / nametag), used to find
     *                    the real name on servers that rename players or fake the profile name; may be null.
     */
    public static Resolution resolveLeft(String ign, String displayText, GTLTaggerConfig config) {
        String name = TierDatabase.findName(ign, displayText, config.matchDisplayNames);
        if (name == null) {
            return null;
        }
        Map<String, TierEntry> tested = TierDatabase.getAll(name);
        if (tested.isEmpty()) {
            return null;
        }

        if (config.automaticDetectionEnabled) {
            String detected = KitDetector.detect();
            if (detected != null && ranked(tested.get(detected))) {
                return new Resolution(detected, tested.get(detected));
            }
        }

        TierEntry primary = tested.get(config.gamemode1);
        if (ranked(primary)) {
            return new Resolution(config.gamemode1, primary);
        }

        if (config.smartFallback) {
            Resolution best = best(tested);
            if (best != null) {
                return best;
            }
        }

        if (config.showUnranked) {
            return new Resolution(config.gamemode1, new TierEntry(TierText.UNRANKED, null));
        }
        return null;
    }

    public static Resolution resolveRight(String ign, GTLTaggerConfig config) {
        return resolveRight(ign, null, config);
    }

    public static Resolution resolveRight(String ign, String displayText, GTLTaggerConfig config) {
        String name = TierDatabase.findName(ign, displayText, config.matchDisplayNames);
        if (name == null) {
            return null;
        }
        TierEntry entry = TierDatabase.get(name, config.gamemode2);
        if (!ranked(entry)) {
            return null;
        }
        Resolution left = resolveLeft(ign, displayText, config);
        if (left != null && config.gamemode2.equals(left.gamemode())) {
            return null;
        }
        return new Resolution(config.gamemode2, entry);
    }

    /** The player's best ranked tier across every kit (ties: core kits first, in cycle order), or null if none is ranked. */
    public static Resolution best(Map<String, TierEntry> tested) {
        List<Resolution> sorted = sortedRanked(tested);
        return sorted.isEmpty() ? null : sorted.get(0);
    }

    /** Every ranked kit of this player, best tier first. */
    public static List<Resolution> sortedRanked(Map<String, TierEntry> tested) {
        List<Resolution> out = new ArrayList<>();
        if (tested == null) {
            return out;
        }
        for (Map.Entry<String, TierEntry> e : tested.entrySet()) {
            if (ranked(e.getValue())) {
                out.add(new Resolution(e.getKey(), e.getValue()));
            }
        }
        out.sort((a, b) -> {
            int byScore = Integer.compare(TierText.score(a.entry().tier), TierText.score(b.entry().tier));
            if (byScore != 0) {
                return byScore;
            }
            int ia = Gamemodes.CORE.indexOf(a.gamemode());
            int ib = Gamemodes.CORE.indexOf(b.gamemode());
            ia = ia < 0 ? Integer.MAX_VALUE : ia;
            ib = ib < 0 ? Integer.MAX_VALUE : ib;
            if (ia != ib) {
                return Integer.compare(ia, ib);
            }
            return a.gamemode().compareToIgnoreCase(b.gamemode());
        });
        return out;
    }
}
