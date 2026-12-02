package com.gtltagger.tracking;

import com.gtltagger.data.TierDatabase;
import com.gtltagger.data.TierEntry;
import com.gtltagger.tag.TierText;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * A player's GTL tier AS KNOWN BY THIS CLIENT at the moment an event happened.
 *
 * status: ranked | unranked | untested | unknown | unavailable
 *  - unavailable: tier data was not loaded at all (API unreachable, no cache)
 *  - unknown:     no gamemode known, or the player is not in the tier data
 *  - untested:    the player is on the list but has no entry for this gamemode
 *  - unranked:    an entry exists but carries no tier number
 *  - ranked:      HT1..LT5
 * Nothing is ever invented: a missing tier stays missing and keeps its reason.
 */
public record TierRef(String tier, String status) {

    private static final Pattern RANKED = Pattern.compile("^(HT|LT)[1-5]$");

    public static final TierRef UNKNOWN = new TierRef(null, "unknown");

    public static TierRef forPlayer(String ign, String gamemode) {
        if (!TierDatabase.hasData()) {
            return new TierRef(null, "unavailable");
        }
        if (gamemode == null || ign == null) {
            return UNKNOWN;
        }
        String name = TierDatabase.findName(ign, null, false);
        if (name == null) {
            return UNKNOWN;
        }
        TierEntry entry = TierDatabase.get(name, gamemode);
        if (entry == null) {
            return new TierRef(null, "untested");
        }
        if (TierText.isRanked(entry.tier)) {
            String code = entry.tier.trim().toUpperCase(java.util.Locale.ROOT);
            return RANKED.matcher(code).matches() ? new TierRef(code, "ranked") : UNKNOWN;
        }
        return new TierRef(null, "unranked");
    }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("tier", tier);
        m.put("status", status);
        return m;
    }
}
