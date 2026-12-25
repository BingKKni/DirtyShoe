package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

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

    // 捕获时不改源部件，恢复时只对父骨骼外扩
    @Test
    void scaleSnapshotIncludesChildren() {
        ModelPart child = new ModelPart(List.of(), Map.of());
        ModelPart root = new ModelPart(List.of(), Map.of("leg", child));
        ModelPart target = new ModelPart(List.of(), Map.of());
        PoseModel.PartSnapshot snapshot;

        root.xScale = 1.2f;
        root.yScale = 0.9f;
        root.zScale = 1.4f;
        child.xScale = 0.8f;
        snapshot = PoseModel.PartSnapshot.capture(root, true, new PoseModel.PartSnapshot[]{
            PoseModel.PartSnapshot.capture(child, false, null)
        });
        snapshot.apply(target);
        assertEquals(1.2f, root.xScale);
        // 验证每个轴的原始缩放与外扩系数相乘
        assertEquals(1.2f * DirtyTextures.Const.ARMOR_SCALE_XZ, target.xScale);
        assertEquals(0.9f * DirtyTextures.Const.ARMOR_SCALE_Y, target.yScale);
        assertEquals(1.4f * DirtyTextures.Const.ARMOR_SCALE_XZ, target.zScale);
        snapshot.children()[0].apply(target);
        assertEquals(0.8f, target.xScale);
    }
}
