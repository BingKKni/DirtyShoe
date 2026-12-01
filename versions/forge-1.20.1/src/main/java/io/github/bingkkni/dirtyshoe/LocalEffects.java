package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import java.util.*;

/** UI-only effect instances: never inserted into a player's synchronized effect map or a registry. */
public final class LocalEffects {
    private static final class VisualEffect extends MobEffect {
        private final String key;
        VisualEffect(String key, int color) { super(MobEffectCategory.NEUTRAL, color); this.key = key; }
        @Override public String getDescriptionId() { return "effect.dirtyshoe." + key; }
        @Override public Component getDisplayName() { return Component.translatable(getDescriptionId()); }
    }

    private static final class VisualEffectInstance extends MobEffectInstance {
        private final MobEffect visual;
        VisualEffectInstance(MobEffect visual, int ticks, int amplifier) {
            super(MobEffects.MOVEMENT_SPEED, ticks, amplifier, false, false, true);
            this.visual = visual;
        }
        @Override public MobEffect getEffect() { return visual; }
    }

    public static final MobEffect WET = new VisualEffect("wet", 0x4f9daa);
    public static final MobEffect DRY = new VisualEffect("dry", 0xc89856);
    public static final ResourceLocation WET_SPRITE = new ResourceLocation("dirtyshoe", "wet");
    public static final ResourceLocation DRY_SPRITE = new ResourceLocation("dirtyshoe", "dry");
    public static final ResourceLocation WET_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "wet_classic");
    public static final ResourceLocation DRY_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "dry_classic");

    public static Collection<MobEffectInstance> append(Collection<MobEffectInstance> original) {
        var engine = DirtyShoeClient.engine();
        if (engine == null) return original;
        List<MobEffectInstance> result = new ArrayList<>(original);
        add(result, engine.climate, true);
        add(result, engine.climate, false);
        return result;
    }

    private static void add(List<MobEffectInstance> list, Climate climate, boolean wet) {
        int level = Math.max(Climate.level(wet ? climate.automaticWet : climate.automaticDry), wet ? climate.wetCommand.level : climate.dryCommand.level);
        if (level == 0) return;
        double remaining = climate.remaining(wet);
        int ticks = remaining < 0 ? -1 : (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.ceil(remaining * 20)));
        list.add(new VisualEffectInstance(wet ? WET : DRY, ticks, level - 1));
    }

    private static boolean useClassicEffectStyle() {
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

    public static ResourceLocation sprite(MobEffect effect) {
        if (effect == WET) return useClassicEffectStyle() ? WET_CLASSIC_SPRITE : WET_SPRITE;
        if (effect == DRY) return useClassicEffectStyle() ? DRY_CLASSIC_SPRITE : DRY_SPRITE;
        return null;
    }

    public static Component name(MobEffectInstance effect) {
        if (effect.getEffect() != WET && effect.getEffect() != DRY) return null;
        int level = effect.getAmplifier() + 1;
        String[] roman = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        return effect.getEffect().getDisplayName().copy().append(" " + (level <= 10 ? roman[level] : level));
    }
}
