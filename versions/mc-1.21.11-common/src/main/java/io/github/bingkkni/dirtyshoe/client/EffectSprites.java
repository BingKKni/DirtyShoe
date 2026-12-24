package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;

// 适配当前版本的状态效果图集路径
public final class EffectSprites {
    // 默认与经典材质包的虚拟图标
    private static final class Const {
        static final Identifier WET = Identifier.parse("dirtyshoe:mob_effect/wet"); // 潮湿图标
        static final Identifier DRY = Identifier.parse("dirtyshoe:mob_effect/dry"); // 干燥图标
        static final Identifier WET_CLASSIC = Identifier.parse("dirtyshoe:mob_effect/wet_classic"); // 经典潮湿图标
        static final Identifier DRY_CLASSIC = Identifier.parse("dirtyshoe:mob_effect/dry_classic"); // 经典干燥图标

        private Const() {}
    }

    private EffectSprites() {}

    // 只替换本模组的虚拟效果，其他效果交给原版解析
    public static Identifier sprite(Holder<MobEffect> effect) {
        if (effect == LocalEffects.WET) return LocalEffects.useClassicEffectStyle() ? Const.WET_CLASSIC : Const.WET;
        if (effect == LocalEffects.DRY) return LocalEffects.useClassicEffectStyle() ? Const.DRY_CLASSIC : Const.DRY;
        return null;
    }
}
