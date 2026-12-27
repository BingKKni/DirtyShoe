package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 直接使用游戏图像与骨骼对象验证延迟绘制所需的数据
class ModernRenderTest {
    // 旧版皮肤镜像时躯干与双臂的原色和透明度均不能丢失
    @Test
    void legacySkinPreservesTorsoAndArmAlpha() {
        NativeImage source = new NativeImage(64, 32, true);

        source.fillRect(0, 0, 64, 32, 0xff332211);
        source.setPixel(44, 20, 0x80123456);
        try (var image = TexturePixels.normalizeSkin(source)) {
            assertEquals(64, image.getHeight());
            assertEquals(0xff332211, image.getPixel(34, 21));
            assertEquals(0x80123456, image.getPixel(44, 20));
            assertEquals(0x80123456, image.getPixel(39, 52));
            assertEquals(0, image.getPixel(20, 36));
        }
    }

    // 高清单元应按透明度加权而非平分颜色
    @Test
    void weightedTextureSample() {
        try (var image = new NativeImage(2, 1, true)) {
            image.setPixel(0, 0, 0xffff0000);
            image.setPixel(1, 0, 0x550000ff);
            assertEquals(0xffbf003f, TexturePixels.sample(image, 0, 0, 1, 1));
        }
    }

    // 模拟共用护甲的动画覆盖和异常中断，沿用游戏的全树姿态重置逻辑
    private static final class Armor extends Model<Float> {
        int calls;

        // 双腿之外还包含不参与叠加的父骨骼
        Armor(ModelPart right, ModelPart left) {
            super(new ModelPart(List.of(), Map.of("right", right, "left", left)), id -> null);
        }

        // 仅执行动画后才写入当前玩家的双腿及子节点变换
        @Override
        public void setupAnim(Float angle) {
            ModelPart right = root.getChild("right");
            ModelPart left = root.getChild("left");
            ModelPart child = right.getChild("child");

            super.setupAnim(angle);
            calls++;
            root.visible = false;
            root.setInitialPose(PartPose.offset(1, 2, 3));
            right.xRot = angle;
            right.xScale = 1.2f;
            right.yScale = 0.9f;
            right.zScale = 1.4f;
            left.z = angle;
            child.yRot = angle;
            child.xScale = 0.8f;
            child.skipDraw = true;
            if (angle == 0) throw new IllegalStateException();
        }
    }

    // 两次提交后倒序绘制，验证当前玩家动画、子骨骼、外扩及异常还原
    @Test
    void captureAnimatesBothLegsAndRestoresSharedModel() {
        ModelPart child = new ModelPart(List.of(), Map.of());
        ModelPart right = new ModelPart(List.of(), Map.of("child", child));
        ModelPart left = new ModelPart(List.of(), Map.of());
        ModelPart target = new ModelPart(List.of(), Map.of());
        Armor model = new Armor(right, left);
        PoseModel[] legs = {
            new PoseModel(right, new ModelPart(List.of(), Map.of("child", target))),
            new PoseModel(left, new ModelPart(List.of(), Map.of()))
        };
        PoseModel.PartSnapshot[] first;
        PoseModel.PartSnapshot[] second;

        model.root().x = 9;
        right.xRot = 3;
        left.z = 4;
        child.xScale = 2;
        first = PoseModel.capture(model, 0.25f, legs);
        assertEquals(3, right.xRot);
        assertEquals(4, left.z);
        second = PoseModel.capture(model, -0.75f, legs);
        assertEquals(2, model.calls);
        assertThrows(IllegalStateException.class, () -> PoseModel.capture(model, 0f, legs));
        assertEquals(9, model.root().x);
        assertEquals(PartPose.ZERO, model.root().getInitialPose());
        assertTrue(model.root().visible);
        assertEquals(3, right.xRot);
        assertEquals(1, right.xScale);
        assertEquals(2, child.xScale);
        assertFalse(child.skipDraw);
        for (int i = 0; i < legs.length; i++) legs[i].setupAnim(second[i]);
        assertEquals(-0.75f, legs[0].root().xRot);
        assertEquals(-0.75f, legs[1].root().z);
        for (int i = 0; i < legs.length; i++) legs[i].setupAnim(first[i]);
        assertEquals(0.25f, legs[0].root().xRot);
        assertEquals(0.25f, legs[1].root().z);
        assertEquals(0.25f, target.yRot);
        assertTrue(target.skipDraw);
        // 验证每个轴的原始缩放与外扩系数相乘，子节点只继承父级外扩
        assertEquals(1.2f * DirtyTextures.Const.ARMOR_SCALE_XZ, legs[0].root().xScale);
        assertEquals(0.9f * DirtyTextures.Const.ARMOR_SCALE_Y, legs[0].root().yScale);
        assertEquals(1.4f * DirtyTextures.Const.ARMOR_SCALE_XZ, legs[0].root().zScale);
        assertEquals(0.8f, target.xScale);
    }
}
