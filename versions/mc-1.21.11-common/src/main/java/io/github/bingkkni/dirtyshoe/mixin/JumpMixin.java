package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 监听本地玩家从地面起跳动作，通知物理引擎记录滞空跳跃与干燥抖落状态
@Mixin(LivingEntity.class)
public abstract class JumpMixin {
    // 仅在触发实体为当前本地玩家时通知引擎开始跳跃结算
    @Inject(method = "jumpFromGround", at = @At("TAIL"))
    private void dirtyshoe$jump(CallbackInfo ci) {
        DirtyShoeEngine engine = ClientRuntime.engine();

        if ((Object) this == Minecraft.getInstance().player && engine != null) engine.jump();
    }
}
