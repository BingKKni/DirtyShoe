package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.Gui;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// 向 HUD 状态效果栏注入本地潮湿与干燥虚拟图标
@Mixin(Gui.class)
public abstract class HudEffectsMixin {
    // 扩展 HUD 渲染读取的活跃效果集合以显示潮湿与干燥图标
    @ModifyExpressionValue(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) {
        return LocalEffects.collect(original, true);
    }
}
