package io.github.bingkkni.dirtyshoe.client;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.mixin.PlayerRendererAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

// 提取玩家左右腿骨骼及实体缩放，供流体采样器复用当前版本的渲染变换
record LegPose(ModelPart right, ModelPart left, float scale) {
    // 还原玩家模型的根变换，非原版玩家渲染器不参与采样
    static LegPose prepare(Minecraft mc, PoseStack pose) {
        float scale;
        float limbPos;
        float limbSpeed;
        AbstractClientPlayer p = mc.player;
        PlayerModel<AbstractClientPlayer> model;
        Vec3 offset;

        if (!(mc.getEntityRenderDispatcher().getRenderer(p) instanceof PlayerRenderer renderer)) return null;
        // 按原版玩家动画计算双腿摆幅和潜行姿态
        model = renderer.getModel();
        limbPos = p.walkAnimation.position(1.0f);
        limbSpeed = Math.min(p.walkAnimation.speed(1.0f), 1.0f);
        model.crouching = p.isCrouching();
        model.attackTime = p.getAttackAnim(1.0f);
        model.riding = p.isPassenger();
        model.young = p.isBaby();
        model.prepareMobModel(p, limbPos, limbSpeed, 1.0f);
        model.setupAnim(p, limbPos, limbSpeed, p.tickCount, Mth.wrapDegrees(p.yHeadRot - p.yBodyRot), p.getXRot());
        // 按实体缩放、身体旋转和玩家模型偏移还原渲染矩阵
        scale = p.getScale();
        offset = renderer.getRenderOffset(p, 1.0f);
        pose.translate(offset.x, offset.y, offset.z);
        pose.scale(scale, scale, scale);
        ((PlayerRendererAccess) renderer).dirtyshoe$rotations(p, pose, p.tickCount, p.yBodyRot, 1.0f, scale);
        pose.scale(-1.0f, -1.0f, 1.0f);
        ((PlayerRendererAccess) renderer).dirtyshoe$scale(p, pose, 1.0f);
        pose.translate(0.0, -1.501, 0.0);
        return new LegPose(model.rightLeg, model.leftLeg, scale);
    }
}
