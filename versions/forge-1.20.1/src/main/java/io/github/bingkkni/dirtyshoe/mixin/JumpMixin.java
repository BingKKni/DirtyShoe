package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入生物起跳方法，捕获本地玩家离地跳跃以驱动跳跃积灰与干尘抖落计算
@Mixin(LivingEntity.class)
public abstract class JumpMixin {
    // 在 jumpFromGround 执行完成后，仅针对本地客户端玩家通知引擎进入跳跃状态
    @Inject(method = "jumpFromGround", at = @At("TAIL"))
    private void dirtyshoe$jump(CallbackInfo ci) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if ((Object) this == Minecraft.getInstance().player && engine != null) engine.jump();
    }
}
