package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(PlayerRenderer.class)
public interface PlayerRendererAccess {
    @Invoker("setupRotations")
    void dirtyshoe$rotations(AbstractClientPlayer player, PoseStack pose, float ageInTicks, float bodyRot, float partialTick);
    @Invoker("scale")
    void dirtyshoe$scale(AbstractClientPlayer player, PoseStack pose, float partialTick);
}
