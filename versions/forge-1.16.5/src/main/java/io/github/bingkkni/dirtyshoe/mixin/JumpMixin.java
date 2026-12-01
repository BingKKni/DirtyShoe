package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
public abstract class JumpMixin {
    @Inject(method = "jumpFromGround", at = @At("TAIL"))
    private void dirtyshoe$jump(CallbackInfo ci) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if ((Object) this == Minecraft.getInstance().player && engine != null) engine.jump();
    }
}
