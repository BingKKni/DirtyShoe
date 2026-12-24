package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.mixin.AvatarRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.phys.Vec3;

// 提取玩家左右腿骨骼及实体缩放，供流体采样器复用当前版本的渲染变换
record LegPose(ModelPart right, ModelPart left, float scale) {
    // 还原玩家模型的根变换，非原版玩家渲染器不参与采样
    @SuppressWarnings({"rawtypes", "unchecked"})
    static LegPose prepare(Minecraft mc, PoseStack pose) {
        var p = mc.player;
        AvatarRenderState state;
        PlayerModel model;
        Vec3 offset;

        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof AvatarRenderer avatar)) return null;
        // 复现原版渲染器的姿态提取与变换链，确保走路摆腿、潜行、游泳等姿势下采样坐标与视觉一致
        state = (AvatarRenderState) avatar.createRenderState();
        avatar.extractRenderState(p, state, 1.0f);
        model = (PlayerModel) avatar.getModel();
        model.setupAnim(state);
        offset = avatar.getRenderOffset(state);
        pose.translate(offset.x, offset.y, offset.z);
        pose.scale(state.scale, state.scale, state.scale);
        ((AvatarRendererAccess) avatar).dirtyshoe$rotations(state, pose, state.bodyRot, state.scale);
        pose.scale(-1.0f, -1.0f, 1.0f);
        ((AvatarRendererAccess) avatar).dirtyshoe$scale(state, pose);
        pose.translate(0.0, -1.501, 0.0);
        model.root().translateAndRotate(pose);
        return new LegPose(model.rightLeg, model.leftLeg, state.scale);
    }
}
