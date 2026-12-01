package com.gtltagger.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import com.gtltagger.GTLTaggerMod;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * All user-configurable settings (spec section 8), persisted to
 * <config>/gtltagger.json. Keybindings themselves are NOT stored
 * here — Minecraft's own KeyBinding system persists those to
 * options.txt automatically once registered.
 */
public class GTLTaggerConfig {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path PATH = FabricLoader.getInstance().getConfigDir().resolve("gtltagger.json");

    // --- Gamemodes / tier display (section 2 / 4 / 8) ---
    // Left and right are each: which kit its tier is for, and which
    // surface(s) show it. There's no separate "enable 2nd gamemode"
    // switch anymore - the right side is simply on whenever
    // rightSurface isn't OFF.
    public String gamemode1 = "NethPot";
    public String gamemode2 = "Crystal";
    public DisplaySurface leftSurface = DisplaySurface.BOTH;
    public DisplaySurface rightSurface = DisplaySurface.BOTH;

    /** Short ("LT5") vs full ("Low Tier 5") tier text - applies ONLY to the in-world nametag; TAB (and the HUD) always use the short form. */
    public TierNameFormat tierNameFormat = TierNameFormat.SHORT;

    // --- Which tier a player shows when they are not ranked in the chosen kit ---
    /** Players on the list but without a tier in the shown kit get an "Unranked" tag instead of nothing. */
    public boolean showUnranked = true;
    /** If the player is not ranked in the chosen kit, show their best tier in any kit instead. */
    public boolean smartFallback = true;
    /** On servers that rename players / fake profile names, also look for the real name inside the TAB/nametag text. */
    public boolean matchDisplayNames = true;

    // --- Automatic kit detection (section 6 / 8) ---
    public boolean automaticDetectionEnabled = true;

    // --- HUD (section 7 / 8) ---
    public boolean hudEnabled = true;
    public int hudX = 8;
    public int hudY = 8;
    /** Also show the peak tier and the player's other best kits on the HUD. */
    public boolean hudDetailed = true;

    // --- Badges (booster gem / tester shield) and text font ---
    /** Show a booster gem after the name of server boosters. */
    public boolean showBoosterBadge = true;
    /** Show a shield after the name of certified testers. */
    public boolean showTesterBadge = true;
    /** Where the badges appear (TAB list, nametag, both or neither). */
    public DisplaySurface badgeSurface = DisplaySurface.BOTH;
    /** Draw tier text in the bundled Outfit Bold font instead of the default Minecraft font. */
    public boolean customFont = true;

    // --- Tracking (OPT-IN statistics about your own fights; see TRACKING.md). OFF by default. ---
    /** Master switch. Enabled by default on a fresh install; users can disable it with /gtltagger tracking off. */
    public boolean trackingEnabled = true;
    /** Current disclosure policy accepted by the default-on installation. */
    public int trackingConsentVersion = 1;
    /** Whether the first-launch tracking notice has been shown in-game. */
    public boolean trackingNoticeShown = false;
    /** Override for the tracking API base URL (empty = the GlobalTierlist API). */
    public String trackingApiUrl = "";

    // --- Anonymous usage telemetry (used by telemetry/Telemetry.java) ---
    public boolean telemetryEnabled = false;
    public String telemetryInstallId = null;
    public long telemetryLastSentDay = 0L;

    private static GTLTaggerConfig instance;

    public static GTLTaggerConfig get() {
        if (instance == null) {
            instance = load();
        }
        return instance;
    }

    private static GTLTaggerConfig load() {
        if (Files.exists(PATH)) {
            try (Reader reader = Files.newBufferedReader(PATH, StandardCharsets.UTF_8)) {
                GTLTaggerConfig loaded = GSON.fromJson(reader, GTLTaggerConfig.class);
                if (loaded != null) {
                    return loaded;
                }
            } catch (IOException | RuntimeException e) {
                GTLTaggerMod.LOGGER.warn("Failed to read gtltagger.json, using defaults", e);
            }
        }
        return new GTLTaggerConfig();
    }

    public void save() {
        try {
            Files.createDirectories(PATH.getParent());
            try (Writer writer = Files.newBufferedWriter(PATH, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
        } catch (IOException e) {
            GTLTaggerMod.LOGGER.warn("Failed to save gtltagger.json", e);
        }
    }
}
