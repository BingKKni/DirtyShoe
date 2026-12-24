package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.client.EffectSprites;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.Gui;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 向 HUD 状态效果栏注入本地潮湿与干燥虚拟图标
@Mixin(Gui.class)
public abstract class HudEffectsMixin {
    // 扩展 HUD 渲染读取的活跃效果集合以显示潮湿与干燥图标
    @ModifyExpressionValue(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) {
        return LocalEffects.collect(original, true);
    }

    // 拦截状态效果贴图解析，为潮湿与干燥虚拟效果返回对应图标路径
    @Inject(method = "getMobEffectSprite", at = @At("HEAD"), cancellable = true)
    private static void dirtyshoe$sprite(Holder<MobEffect> effect, CallbackInfoReturnable<Identifier> cir) {
        Identifier sprite = EffectSprites.sprite(effect);

        if (sprite != null) cir.setReturnValue(sprite);
    }
}
