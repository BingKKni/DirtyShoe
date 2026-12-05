package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Holder;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import java.util.*;

/** UI-only effect instances: never inserted into a player's synchronized effect map or a registry. */
public final class LocalEffects {
    private static final Identifier WET_SPRITE = Identifier.parse("dirtyshoe:mob_effect/wet");
    private static final Identifier DRY_SPRITE = Identifier.parse("dirtyshoe:mob_effect/dry");
    private static final Identifier WET_CLASSIC_SPRITE = Identifier.parse("dirtyshoe:mob_effect/wet_classic");
    private static final Identifier DRY_CLASSIC_SPRITE = Identifier.parse("dirtyshoe:mob_effect/dry_classic");
    private static final String[] ROMAN = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
    private static volatile Boolean classicEffectStyle;

    private static final class VisualEffect extends MobEffect {
        private final String key;
        VisualEffect(String key, int color) { super(MobEffectCategory.NEUTRAL, color); this.key = key; }
        @Override public String getDescriptionId() { return "effect.dirtyshoe." + key; }
        @Override public Component getDisplayName() { return Component.translatable(getDescriptionId()); }
    }
    public static final Holder<MobEffect> WET = Holder.direct(new VisualEffect("wet", 0x4f9daa));
    public static final Holder<MobEffect> DRY = Holder.direct(new VisualEffect("dry", 0xc89856));
    public static void invalidateStyleCache() { classicEffectStyle = null; }
    public static Collection<MobEffectInstance> append(Collection<MobEffectInstance> original) {
        return collect(original, false);
    }
    public static Collection<MobEffectInstance> appendHud(Collection<MobEffectInstance> original) {
        return collect(original, true);
    }
    private static Collection<MobEffectInstance> collect(Collection<MobEffectInstance> original, boolean hud) {
        var engine = DirtyShoeClient.engine();
        if (engine == null) return original;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.player.isSpectator()) return original;
        Climate climate = engine.climate;
        int wetLevel = effectLevel(climate, true);
        int dryLevel = effectLevel(climate, false);
        if (wetLevel == 0 && dryLevel == 0) return original;
        List<MobEffectInstance> result = new ArrayList<>(original.size() + 2);
        result.addAll(original);
        if (wetLevel > 0) add(result, climate, true, wetLevel, hud);
        if (dryLevel > 0) add(result, climate, false, dryLevel, hud);
        return result;
    }
    private static int effectLevel(Climate climate, boolean wet) {
        return Math.max(Climate.level(wet ? climate.automaticWet : climate.automaticDry), wet ? climate.wetCommand.level : climate.dryCommand.level);
    }
    private static void add(List<MobEffectInstance> list, Climate climate, boolean wet, int level, boolean hud) {
        double remaining = hud ? -1 : climate.remaining(wet);
        int ticks = remaining < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.ceil(remaining * 20)));
        list.add(new MobEffectInstance(wet ? WET : DRY, ticks, level - 1, false, false, true));
    }
    private static boolean useClassicEffectStyle() {
        Boolean cached = classicEffectStyle;
        if (cached != null) return cached.booleanValue();
        boolean computed = computeClassicEffectStyle();
        classicEffectStyle = computed;
        return computed;
    }
    private static boolean computeClassicEffectStyle() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getResourcePackRepository() == null) return false;
        for (String id : mc.getResourcePackRepository().getSelectedIds()) {
            if ("programmer_art".equals(id) || "programer_art".equals(id)
                    || id.endsWith(":programmer_art") || id.endsWith(":programer_art")) {
                return true;
            }
        }
        return false;
    }
    public static Identifier sprite(Holder<MobEffect> effect) {
        if (effect == WET) return useClassicEffectStyle() ? WET_CLASSIC_SPRITE : WET_SPRITE;
        if (effect == DRY) return useClassicEffectStyle() ? DRY_CLASSIC_SPRITE : DRY_SPRITE;
        return null;
    }
    public static Component name(MobEffectInstance effect) {
        if (effect.getEffect() != WET && effect.getEffect() != DRY) return null;
        int level = effect.getAmplifier() + 1;
        return effect.getEffect().value().getDisplayName().copy().append(" " + (level <= 10 ? ROMAN[level] : level));
    }
}
