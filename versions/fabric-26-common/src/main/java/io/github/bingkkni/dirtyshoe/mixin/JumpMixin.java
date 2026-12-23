package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 监听本地玩家从地面起跳动作，通知物理引擎开始滞空跳跃与浮尘抖落结算
@Mixin(LivingEntity.class)
public abstract class JumpMixin {
    // 仅在触发实体为当前本地玩家时通知引擎记录起跳
    @Inject(method = "jumpFromGround", at = @At("TAIL"))
    private void dirtyshoe$jump(CallbackInfo ci) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if ((Object) this == Minecraft.getInstance().player && engine != null) engine.jump();
    }
}
