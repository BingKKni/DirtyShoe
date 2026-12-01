package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AvatarRenderer.class)
public interface AvatarRendererAccess {
    @Invoker("setupRotations") void dirtyshoe$rotations(AvatarRenderState state, PoseStack pose, float bodyRot, float scale);
    @Invoker("scale") void dirtyshoe$scale(AvatarRenderState state, PoseStack pose);
}
