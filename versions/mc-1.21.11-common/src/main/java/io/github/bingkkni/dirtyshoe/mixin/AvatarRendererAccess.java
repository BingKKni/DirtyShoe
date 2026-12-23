package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// 暴露 AvatarRenderer 的姿态旋转与缩放方法，供流体采样复现完整渲染骨骼变换
@Mixin(AvatarRenderer.class)
public interface AvatarRendererAccess {
    // 调用受保护的 setupRotations 应用角色朝向与身体旋转
    @Invoker("setupRotations")
    void dirtyshoe$rotations(AvatarRenderState state, PoseStack pose, float bodyRot, float scale);

    // 调用受保护的 scale 应用玩家模型基础缩放
    @Invoker("scale")
    void dirtyshoe$scale(AvatarRenderState state, PoseStack pose);
}
