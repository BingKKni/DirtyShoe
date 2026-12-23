package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.screens.inventory.EffectsInInventory;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 向 26.x 背包状态效果侧栏注入本地潮湿与干燥虚拟条目及其等级名称
@Mixin(EffectsInInventory.class)
public abstract class InventoryEffectsMixin {
    // 拦截 26.x 背包效果渲染状态提取，追加潮湿与干燥虚拟效果及剩余倒计时
    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) {
        return LocalEffects.collect(original, false);
    }

    // 拦截背包效果名称格式化，支持全部等级的罗马/数字后缀展示
    @Inject(method = "getEffectName", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$name(MobEffectInstance effect, CallbackInfoReturnable<Component> cir) {
        Component name = LocalEffects.name(effect);

        if (name != null) cir.setReturnValue(name);
    }
}
