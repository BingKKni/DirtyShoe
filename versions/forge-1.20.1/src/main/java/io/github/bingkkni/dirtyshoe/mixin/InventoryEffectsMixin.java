package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 注入背包界面状态效果列表，展示本地潮湿/干燥视觉效果及其自定义等级名称
@Mixin(EffectRenderingInventoryScreen.class)
public abstract class InventoryEffectsMixin {
    // 替换背包界面的效果集合，以详情模式追加带真实剩余时长的潮湿/干燥效果
    @ModifyVariable(method = "renderEffects", at = @At("STORE"), ordinal = 0)
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> effects) {
        return LocalEffects.collect(effects, false);
    }

    // 拦截效果标题文本生成，为虚拟潮湿/干燥效果返回格式化后的名称与等级
    @Inject(method = "getEffectName", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$name(MobEffectInstance effect, CallbackInfoReturnable<Component> cir) {
        Component name = LocalEffects.name(effect);

        if (name != null) cir.setReturnValue(name);
    }
}
