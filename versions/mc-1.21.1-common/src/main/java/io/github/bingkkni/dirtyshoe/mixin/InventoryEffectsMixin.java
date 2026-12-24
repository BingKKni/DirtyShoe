package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 向背包界面的状态效果侧栏注入本地潮湿与干燥条目及其等级名称
@Mixin(EffectRenderingInventoryScreen.class)
public abstract class InventoryEffectsMixin {
    // 扩展背包效果列表以显示潮湿与干燥效果及实时剩余时长
    @ModifyExpressionValue(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) {
        return LocalEffects.collect(original, false);
    }

    // 拦截背包效果标题格式化，支持超过原版常规档位的等级文本显示
    @Inject(method = "getEffectName", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$name(MobEffectInstance effect, CallbackInfoReturnable<Component> cir) {
        Component name = LocalEffects.name(effect);

        if (name != null) cir.setReturnValue(name);
    }
}
