package com.gtltagger.client.hud;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.data.TierDatabase;
import com.gtltagger.data.TierEntry;
import com.gtltagger.detect.KitDetector;
import com.gtltagger.tag.TierColors;
import com.gtltagger.data.Roster;
import com.gtltagger.tag.TierResolver;
import com.gtltagger.tag.TierText;

import java.util.ArrayList;
import java.util.List;

/**
 * Small transparent overlay showing the LOCAL player's own kit/tier
 * (spec section 7). Position is stored in config and edited via
 * {@link com.gtltagger.client.gui.HudPositionScreen}.
 *
 * Gamemode lines are drawn with the real kit icon, rendered as a font
 * glyph (see {@link HudIconRenderer} / IconGlyphs) so the same code runs
 * on every Minecraft 1.21.x version.
 *
 * Tier line always uses the short tier code ("LT5") - the Short/Full
 * text-format setting applies only to the in-world nametag, not here
 * or in TAB - and is colored per-tier via {@link TierColors}. Never
 * shows a peak tier (see {@link com.gtltagger.client.gui.PlayerSearchScreen}
 * for that - press the player-search keybind to look a peak up).
 */
public final class GTLTaggerHud {

    private static final int BG_COLOR = 0x90101018; // ~31% black - deliberately translucent, not a solid panel
    private static final int PADDING = 4;
    private static final int LINE_HEIGHT = 20;
    private static final int ICON_SIZE = 20; // bumped up from 14 - was rendering as a barely-visible speck
    private static final int ICON_TEXT_GAP = 4;
    private static final int DEFAULT_TEXT_COLOR = 0xFFFFFF;

    private GTLTaggerHud() {
    }

    /** One HUD row: text, the kit icon to draw before it (if any), and a text color override (if any - defaults to white). */
    public record HudLine(String text, String iconKit, Integer color) {
        public HudLine(String text) {
            this(text, null, null);
        }

        public HudLine(String text, String iconKit) {
            this(text, iconKit, null);
        }
    }

    public static void render(DrawContext drawContext, GTLTaggerConfig config) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden) {
            return;
        }

        List<HudLine> lines = buildLines(client, config);
        if (lines.isEmpty()) {
            return;
        }

        renderBox(drawContext, client, lines, config.hudX, config.hudY);
    }

    /** Also used by {@link com.gtltagger.client.gui.HudPositionScreen} for a live preview. */
    public static List<HudLine> buildLines(MinecraftClient client, GTLTaggerConfig config) {
        List<HudLine> lines = new ArrayList<>();
        String ign = client.player.getGameProfile().getName();

        String kit = config.automaticDetectionEnabled ? KitDetector.detect() : null;
        if (kit == null) {
            kit = config.gamemode1;
        }
        String dbName = TierDatabase.findName(ign, null, false);
        java.util.Map<String, TierEntry> tested = dbName != null ? TierDatabase.getAll(dbName) : java.util.Map.of();
        TierEntry entry = tested.get(kit);

        lines.add(new HudLine(kit, kit));
        if (entry != null && TierText.isRanked(entry.tier)) {
            String text = "Tier  " + TierText.shortForm(entry.tier);
            if (config.hudDetailed && entry.peak != null && TierText.isRanked(entry.peak)) {
                text += "  (peak " + TierText.shortForm(entry.peak) + ")";
            }
            lines.add(new HudLine(text, null, TierColors.rgbForTierNumber(TierText.tierNumber(entry.tier))));
        } else {
            lines.add(new HudLine("Tier  " + TierText.UNRANKED, null, TierColors.rgbForTierNumber(-1)));
        }

        if (config.hudDetailed) {
            // Up to three more of your best kits, best tier first.
            int shown = 0;
            for (TierResolver.Resolution r : TierResolver.sortedRanked(tested)) {
                if (r.gamemode().equals(kit)) {
                    continue;
                }
                String code = r.entry().tier;
                lines.add(new HudLine(r.gamemode() + "  " + TierText.shortForm(code), r.gamemode(),
                        TierColors.rgbForTierNumber(TierText.tierNumber(code))));
                if (++shown >= 3) {
                    break;
                }
            }
        }

        if (config.showBoosterBadge && Roster.isBooster(ign)) {
            lines.add(new HudLine("Booster", "Booster", 0xFF73E6));
        }
        if (config.showTesterBadge && Roster.isTester(ign)) {
            lines.add(new HudLine("Tester", "Tester", 0x5CA8FF));
        }
        return lines;
    }

    /** A "Tier: ..." row: "?" and no color for an untested tier, else the short-form, colored tier. Always the short code, like TAB - peak is deliberately not shown here (see PlayerSearchScreen). */
    private static HudLine tierLine(String label, String tier) {
        if (tier == null) {
            return new HudLine(label + "?");
        }
        return new HudLine(label + TierText.shortForm(tier), null,
                TierColors.rgbForTierNumber(TierText.tierNumber(tier)));
    }

    private static boolean hasIcon(HudLine line) {
        return line.iconKit() != null && HudIconRenderer.has(line.iconKit());
    }

    public static void renderBox(DrawContext drawContext, MinecraftClient client, List<HudLine> lines, int x, int y) {
        int maxWidth = 0;
        for (HudLine line : lines) {
            int textWidth = client.textRenderer.getWidth(line.text());
            int lineWidth = hasIcon(line) ? ICON_SIZE + ICON_TEXT_GAP + textWidth : textWidth;
            maxWidth = Math.max(maxWidth, lineWidth);
        }

        int boxWidth = maxWidth + PADDING * 2 + 5; // +5: room for the accent bar
        int boxHeight = lines.size() * LINE_HEIGHT + PADDING * 2;
        drawContext.fill(x, y, x + boxWidth, y + boxHeight, BG_COLOR);

        // Accent bar in the tier color + a faint 1px frame.
        Integer accentRgb = null;
        for (HudLine l : lines) {
            if (l.color() != null) {
                accentRgb = l.color();
                break;
            }
        }
        int accentArgb = 0xFF000000 | (accentRgb != null ? (accentRgb & 0xFFFFFF) : 0x7A7A8C);
        drawContext.fill(x, y, x + 2, y + boxHeight, accentArgb);
        drawContext.fill(x + 2, y, x + boxWidth, y + 1, 0x30FFFFFF);
        drawContext.fill(x + 2, y + boxHeight - 1, x + boxWidth, y + boxHeight, 0x30FFFFFF);
        drawContext.fill(x + boxWidth - 1, y + 1, x + boxWidth, y + boxHeight - 1, 0x30FFFFFF);

        for (int i = 0; i < lines.size(); i++) {
            HudLine line = lines.get(i);
            int rowY = y + PADDING + i * LINE_HEIGHT;
            int textX = x + PADDING + 5;

            if (hasIcon(line)) {
                int iconY = rowY + (LINE_HEIGHT - ICON_SIZE) / 2;
                HudIconRenderer.drawIcon(drawContext, client.textRenderer, line.iconKit(), textX, iconY, true);
                textX += ICON_SIZE + ICON_TEXT_GAP;
            }

            drawContext.drawText(
                    client.textRenderer,
                    line.text(),
                    textX,
                    rowY + 1,
                    line.color() != null ? line.color() : DEFAULT_TEXT_COLOR,
                    true
            );
        }
    }
}
