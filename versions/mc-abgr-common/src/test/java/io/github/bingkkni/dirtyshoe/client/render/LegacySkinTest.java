package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

// 旧版皮肤展开的原生像素回归测试
class LegacySkinTest {
    // 同一画布重新着色时保留裤腿遮罩，并以原图而非残留灰尘为底色
    @Test
    void reusedCanvasPreservesPantsAlphaAndOriginalColor() {
        int u;
        int v;
        LegPixel pixel = LegPixel.ALL.get(0);
        SoilState state = new SoilState(1);

        // 定位右裤腿的外层采样点
        u = pixel.skinU(true);
        v = pixel.skinV(true);
        try (var source = new NativeImage(64, 64, true); var target = new NativeImage(64, 64, true)) {
            source.setPixelRGBA(u, v, 0x80ffffff);
            state.outer.applyVisualPixel(0, 0.5f, 0x000000);
            state.outer.applyVisualPixel(1, 0.5f, 0xffffff);
            TexturePixels.composeSkin(source, target, state);
            assertEquals(0x80808080, target.getPixelRGBA(u, v));
            assertEquals(0, target.getPixelRGBA(u + 1, v));
            state.outer.clear();
            state.outer.applyVisualPixel(0, 0.5f, 0xff0000);
            TexturePixels.composeSkin(source, target, state);
            assertEquals(0x808080ff, target.getPixelRGBA(u, v));
            assertEquals(0x80ffffff, source.getPixelRGBA(u, v));
        }
    }

    // 全不透明帽层应透明，躯干和镜像手臂必须保留不透明原色
    @Test
    void opaqueSkinPreservesTorsoAndArms() {
        NativeImage source = new NativeImage(64, 32, true);

        source.fillRect(0, 0, 64, 32, 0xff332211);
        source.setPixelRGBA(44, 20, 0xff123456);
        try (var image = TexturePixels.normalizeSkin(source)) {
            assertEquals(64, image.getHeight());
            assertEquals(0x00332211, image.getPixelRGBA(40, 8));
            assertEquals(0xff332211, image.getPixelRGBA(34, 21));
            assertEquals(0xff123456, image.getPixelRGBA(44, 20));
            assertEquals(0xff123456, image.getPixelRGBA(39, 52));
            assertEquals(0, image.getPixelRGBA(20, 36));
        }
    }
}
