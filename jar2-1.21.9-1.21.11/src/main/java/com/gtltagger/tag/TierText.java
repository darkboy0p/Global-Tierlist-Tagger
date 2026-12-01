package com.gtltagger.tag;

import com.gtltagger.config.TierNameFormat;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a raw tier code from the GlobalTierlist API (e.g. "LT5",
 * "HT3" - Low Tier / High Tier followed by a number) into display
 * text, and extracts its 1-5 tier number for coloring (see
 * {@link TierColors}).
 *
 * A code without a tier number ("Verified", "", "N/A", ...) is not a
 * ranking at all - players who are only verified on the list have no
 * tier yet - so it is shown as {@link #UNRANKED} (in gray).
 */
public final class TierText {

    /** Text shown for a player who is on the list but has no tier in the shown kit. */
    public static final String UNRANKED = "Unranked";

    private static final Pattern TRAILING_DIGITS = Pattern.compile("(\\d+)$");

    private TierText() {
    }

    /** True if {@code code} carries a tier number (HT3, LT5, RHT2, ...). Anything else counts as unranked. */
    public static boolean isRanked(String code) {
        return tierNumber(code) > 0;
    }

    /** The short form is just the raw code, upper-cased (e.g. "lt5" -> "LT5"); an unranked code becomes "Unranked". */
    public static String shortForm(String code) {
        if (code == null) {
            return null;
        }
        if (!isRanked(code)) {
            return UNRANKED;
        }
        return code.trim().toUpperCase(Locale.ROOT);
    }

    /** The full form spells the prefix out (e.g. "HT3" -> "High Tier 3"). Unrecognized ranked codes pass through unchanged. */
    public static String fullForm(String code) {
        if (code == null) {
            return null;
        }
        if (!isRanked(code)) {
            return UNRANKED;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        if (upper.startsWith("HT")) {
            return "High Tier " + upper.substring(2);
        }
        if (upper.startsWith("LT")) {
            return "Low Tier " + upper.substring(2);
        }
        return code;
    }

    /** {@link #shortForm} or {@link #fullForm}, per {@code format}. */
    public static String render(String code, TierNameFormat format) {
        return format == TierNameFormat.FULL ? fullForm(code) : shortForm(code);
    }

    /** The 1-5 tier number this code represents (for {@link TierColors}), or -1 if it can't be parsed. */
    public static int tierNumber(String code) {
        if (code == null) {
            return -1;
        }
        Matcher matcher = TRAILING_DIGITS.matcher(code.trim());
        if (!matcher.find()) {
            return -1;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /**
     * Sort key, lower = better: tier 1 beats tier 2, and within a tier High
     * Tier beats Low Tier. Unranked sorts last.
     */
    public static int score(String code) {
        int n = tierNumber(code);
        if (n <= 0) {
            return Integer.MAX_VALUE;
        }
        String upper = code.trim().toUpperCase(Locale.ROOT);
        boolean high = upper.startsWith("HT") || upper.startsWith("RHT");
        return n * 2 + (high ? 0 : 1);
    }
}
