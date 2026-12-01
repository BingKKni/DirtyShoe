package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.Climate;
import net.minecraft.client.Minecraft;
import net.minecraft.potion.Effect;
import net.minecraft.potion.EffectInstance;
import net.minecraft.potion.EffectType;
import net.minecraft.potion.Effects;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.ITextComponent;
import net.minecraft.util.text.TranslationTextComponent;
import java.util.*;

/** UI-only effect instances: never inserted into a player's synchronized effect map or a registry. */
public final class LocalEffects {
    private static final class VisualEffect extends Effect {
        private final String key;
        VisualEffect(String key, int color) { super(EffectType.NEUTRAL, color); this.key = key; }
        @Override public String getDescriptionId() { return "effect.dirtyshoe." + key; }
        @Override public ITextComponent getDisplayName() { return new TranslationTextComponent(getDescriptionId()); }
    }

    private static final class VisualEffectInstance extends EffectInstance {
        private final Effect visual;
        VisualEffectInstance(Effect visual, int ticks, int amplifier) {
            super(Effects.MOVEMENT_SPEED, ticks, amplifier, false, false, true);
            this.visual = visual;
        }
        @Override public Effect getEffect() { return visual; }
    }

    public static final Effect WET = new VisualEffect("wet", 0x4f9daa);
    public static final Effect DRY = new VisualEffect("dry", 0xc89856);
    public static final ResourceLocation WET_SPRITE = new ResourceLocation("dirtyshoe", "wet");
    public static final ResourceLocation DRY_SPRITE = new ResourceLocation("dirtyshoe", "dry");
    public static final ResourceLocation WET_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "wet_classic");
    public static final ResourceLocation DRY_CLASSIC_SPRITE = new ResourceLocation("dirtyshoe", "dry_classic");

    public static Collection<EffectInstance> append(Collection<EffectInstance> original) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine == null) return original;
        List<EffectInstance> result = new ArrayList<EffectInstance>(original);
        add(result, engine.climate, true);
        add(result, engine.climate, false);
        return result;
    }

    private static void add(List<EffectInstance> list, Climate climate, boolean wet) {
        int level = Math.max(Climate.level(wet ? climate.automaticWet : climate.automaticDry), wet ? climate.wetCommand.level : climate.dryCommand.level);
        if (level == 0) return;
        double remaining = climate.remaining(wet);
        int ticks = remaining < 0 ? 1000000 : (int) Math.min(Integer.MAX_VALUE, Math.max(1, Math.ceil(remaining * 20)));
        EffectInstance instance = new VisualEffectInstance(wet ? WET : DRY, ticks, level - 1);
        if (remaining < 0) instance.setNoCounter(true);
        list.add(instance);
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

    public static ResourceLocation sprite(Effect effect) {
        if (effect == WET) return useClassicEffectStyle() ? WET_CLASSIC_SPRITE : WET_SPRITE;
        if (effect == DRY) return useClassicEffectStyle() ? DRY_CLASSIC_SPRITE : DRY_SPRITE;
        return null;
    }
}
