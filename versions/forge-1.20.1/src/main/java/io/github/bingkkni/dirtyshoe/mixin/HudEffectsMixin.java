package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.Gui;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// 注入游戏内 HUD 状态效果渲染，向右上角状态栏混入潮湿/干燥视觉图标
@Mixin(Gui.class)
public abstract class HudEffectsMixin {
    // 替换 renderEffects 中的本地效果集合，以 HUD 模式追加虚拟潮湿/干燥效果
    @ModifyVariable(method = "renderEffects", at = @At("STORE"), ordinal = 0)
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> effects) {
        return LocalEffects.collect(effects, true);
    }
}
