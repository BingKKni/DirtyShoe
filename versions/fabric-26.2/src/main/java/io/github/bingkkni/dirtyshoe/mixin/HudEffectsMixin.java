package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.Hud;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 向 MC 26.2 改名后的 Hud 状态效果栏注入本地潮湿与干燥虚拟图标
@Mixin(Hud.class)
public abstract class HudEffectsMixin {
    // 拦截 26.2 Hud 效果提取方法，追加本地潮湿与干燥虚拟状态图标
    @ModifyExpressionValue(method = "extractEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) {
        return LocalEffects.collect(original, true);
    }

    // 拦截图标路径查找，为潮湿与干燥虚拟效果返回对应贴图路径
    @Inject(method = "getMobEffectSprite", at = @At("HEAD"), cancellable = true)
    private static void dirtyshoe$sprite(Holder<MobEffect> effect, CallbackInfoReturnable<Identifier> cir) {
        Identifier sprite = LocalEffects.sprite(effect);

        if (sprite != null) cir.setReturnValue(sprite);
    }
}
