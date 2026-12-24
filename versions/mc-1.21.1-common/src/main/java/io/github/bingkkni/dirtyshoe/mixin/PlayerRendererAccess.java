package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// 暴露 PlayerRenderer 受保护的姿态旋转与缩放方法，供流体采样复现精确腿部变换
@Mixin(PlayerRenderer.class)
public interface PlayerRendererAccess {
    // 调用 PlayerRenderer.setupRotations 对姿态矩阵施加玩家身体旋转变换
    @Invoker("setupRotations")
    void dirtyshoe$rotations(AbstractClientPlayer player, PoseStack pose, float ageInTicks, float bodyRot, float partialTick, float scale);

    // 调用 PlayerRenderer.scale 对姿态矩阵施加玩家模型缩放变换
    @Invoker("scale")
    void dirtyshoe$scale(AbstractClientPlayer player, PoseStack pose, float partialTick);
}
