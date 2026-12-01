package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.matrix.MatrixStack;
import net.minecraft.client.entity.player.AbstractClientPlayerEntity;
import net.minecraft.client.renderer.entity.PlayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PlayerRenderer.class)
public interface PlayerRendererAccess {
    @Invoker("setupRotations")
    void dirtyshoe$rotations(AbstractClientPlayerEntity player, MatrixStack pose, float ageInTicks, float bodyRot, float partialTick);
    @Invoker("scale")
    void dirtyshoe$scale(AbstractClientPlayerEntity player, MatrixStack pose, float partialTick);
}
