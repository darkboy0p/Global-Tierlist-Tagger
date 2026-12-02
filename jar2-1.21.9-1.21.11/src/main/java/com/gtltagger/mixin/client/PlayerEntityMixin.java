package com.gtltagger.mixin.client;

import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import com.gtltagger.client.IconGlyphs;
import com.gtltagger.config.GTLTaggerConfig;
import com.gtltagger.data.Roster;
import com.gtltagger.tag.TierColors;
import com.gtltagger.tag.TierResolver;
import com.gtltagger.tag.TierText;

/**
 * Appends a TierTag to the player's in-world nametag (the label
 * rendered above their head) - same left/right tier data as the TAB
 * list (see {@link TierResolver}), each side independently on/off
 * for the nametag via its own {@code config.leftSurface}/{@code
 * rightSurface} (see {@link com.gtltagger.config.DisplaySurface}).
 * Uses the Short/Full text format setting (unlike TAB, which is
 * always short) - this is the ONLY place that setting applies.
 *
 * Targets PlayerEntity#getDisplayName() rather than a renderer
 * method: the renderer's own label-building method
 * (EntityRenderer#renderLabelIfPresent) changed its own first
 * parameter from the entity itself to a separate "render state"
 * object starting in 1.21.2 (part of that version's rendering
 * refactor), so it isn't a single stable mixin target across this
 * repo's whole 1.21.1-1.21.7 matrix. getDisplayName() is unchanged
 * across that whole range, PlayerEntity already overrides it to
 * build exactly the text the renderer puts above a player's head, and
 * this is the same hook other nametag-editing mods use for this
 * purpose. Side effect: a few other vanilla UI spots that also read
 * getDisplayName() (e.g. the spectator player list) will show the
 * TierTag too - that's normally desirable and is what those other
 * mods do as well.
 *
 * Guarded to the logical client only: Mixin transforms the whole
 * classloader, not just "client-side" code, so on an integrated
 * singleplayer server this class is also loaded for the server's own
 * PlayerEntity instances - and this mod's config/tier data only
 * exists client-side.
 */
@Mixin(PlayerEntity.class)
public abstract class PlayerEntityMixin {

    @Inject(method = "getDisplayName", at = @At("RETURN"), cancellable = true)
    private void gtltagger$appendNametagTierTag(CallbackInfoReturnable<Text> cir) {
        PlayerEntity self = (PlayerEntity) (Object) this;
        // Client-side players only (this mod's config/tier data only exists on the client).
        if (!(self instanceof net.minecraft.client.network.AbstractClientPlayerEntity)) {
            return;
        }

        GTLTaggerConfig config = GTLTaggerConfig.get();
        boolean leftInTag = config.leftSurface.tag;
        boolean rightInTag = config.rightSurface.tag;
        boolean badgesInTag = config.badgeSurface.tag;
        if (!leftInTag && !rightInTag && !badgesInTag) {
            return;
        }

        String ign = self.getName().getString();
        if (ign == null || ign.isEmpty()) {
            return;
        }

        MutableText leftIcon = leftInTag ? buildIconText(TierResolver.resolveLeft(ign, cir.getReturnValue().getString(), config), config) : null;
        MutableText rightIcon = rightInTag ? buildIconText(TierResolver.resolveRight(ign, cir.getReturnValue().getString(), config), config) : null;
        MutableText badges = badgesInTag ? buildBadges(ign, config) : null;
        if (leftIcon == null && rightIcon == null && badges == null) {
            return; // never tested in either slot - spec: do not invent a tier
        }

        MutableText result = Text.empty();
        if (leftIcon != null) {
            result.append(leftIcon).append(Text.literal(" "));
        }
        result.append(cir.getReturnValue());
        if (badges != null) {
            result.append(Text.literal(" ")).append(badges);
        }
        if (rightIcon != null) {
            result.append(Text.literal(" ")).append(rightIcon);
        }
        cir.setReturnValue(result);
    }

    /** Builds "[kit icon glyph] TIER" in the configured Short/Full format - a genuine PNG icon (see {@link IconGlyphs}) followed by the tier code colored per its own tier number - or null if that slot is unresolved. */
    private static MutableText buildIconText(TierResolver.Resolution resolution, GTLTaggerConfig config) {
        if (resolution == null || resolution.entry() == null || resolution.entry().tier == null) {
            return null;
        }
        String tier = resolution.entry().tier;
        MutableText result = Text.empty();
        Character glyph = IconGlyphs.get(resolution.gamemode());
        if (glyph != null) {
            // White so the glyph draws at the icon PNG's real colors instead of being tinted by the tier color below.
            result.append(Text.literal(String.valueOf(glyph.charValue()))
                    .setStyle(Style.EMPTY.withFont(new net.minecraft.text.StyleSpriteSource.Font(IconGlyphs.FONT)).withColor(TextColor.fromRgb(0xFFFFFF))));
            result.append(Text.literal(" "));
        }
        result.append(Text.literal(TierText.render(tier, config.tierNameFormat)).setStyle(tierStyle(tier)));
        return result;
    }

    /** Booster gem / tester shield icons shown after the name (own toggles + surface in settings), or null if neither applies. */
    private static MutableText buildBadges(String ign, GTLTaggerConfig config) {
        boolean booster = config.showBoosterBadge && Roster.isBooster(ign);
        boolean tester = config.showTesterBadge && Roster.isTester(ign);
        if (!booster && !tester) {
            return null;
        }
        MutableText out = Text.empty();
        if (booster) {
            out.append(badgeGlyph("Booster"));
        }
        if (tester) {
            if (booster) {
                out.append(Text.literal(" "));
            }
            out.append(badgeGlyph("Tester"));
        }
        return out;
    }

    private static MutableText badgeGlyph(String key) {
        Character glyph = IconGlyphs.get(key);
        if (glyph == null) {
            return Text.empty();
        }
        // White so the glyph keeps the PNG's real colors.
        return Text.literal(String.valueOf(glyph.charValue()))
                .setStyle(Style.EMPTY.withFont(new net.minecraft.text.StyleSpriteSource.Font(IconGlyphs.FONT)).withColor(TextColor.fromRgb(0xFFFFFF)));
    }

    /** Tier text style: tier color, in the bundled Outfit Bold font unless turned off in settings. */
    private static Style tierStyle(String tier) {
        Style style = Style.EMPTY.withColor(TierColors.forCode(tier));
        return GTLTaggerConfig.get().customFont ? style.withFont(new net.minecraft.text.StyleSpriteSource.Font(IconGlyphs.FONT_TEXT)) : style;
    }
}
