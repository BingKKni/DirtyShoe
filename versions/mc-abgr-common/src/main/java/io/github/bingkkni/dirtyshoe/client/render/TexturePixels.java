package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;

// 共享 NativeImage 使用 ABGR 字节序的版本所需的皮肤展开、采样与混色算法
public final class TexturePixels {
    private TexturePixels() {}

    // 在 NativeImage 内部 ABGR 小端存储格式与逻辑层 ARGB 格式之间互换红蓝通道
    static int swapRedBlue(int color) {
        // 保留透明度与绿色通道，交换红蓝通道位置
        return (color & 0xff00ff00) | ((color & 0xff) << 16) | ((color >> 16) & 0xff);
    }

    // 将逻辑 64x64 皮肤坐标线性缩放到实际贴图分辨率
    private static int sc(int coord, int width) {
        return coord * width / 64;
    }

    // 将矩形区域按水平方向镜像复制到目标坐标
    private static void copyMirrored(NativeImage img, int sx, int sy, int dx, int dy, int bw, int bh) {
        for (int y = 0; y < bh; y++) {
            for (int x = 0; x < bw; x++) {
                // 反向读取源矩形横坐标，保持纵向位置不变
                img.setPixelRGBA(dx + x, dy + y, img.getPixelRGBA(sx + bw - 1 - x, sy + y));
            }
        }
    }

    // 将旧版 2:1 宽扁皮肤展开为正方形布局，按原版规则剥离全不透明帽子底色并镜像展开左腿与左臂
    static NativeImage normalizeSkin(NativeImage src) {
        int w;
        int h;
        int hatX0;
        int hatX1;
        int hatY1;
        int s4;
        int s12;
        boolean hasHatTransparency = false;
        NativeImage dst;

        if (src == null) return null;
        w = src.getWidth();
        h = src.getHeight();
        if (w < 64 || w != h * 2) return src;
        dst = new NativeImage(w, w, true);
        dst.fillRect(0, 0, w, w, 0);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) dst.setPixelRGBA(x, y, src.getPixelRGBA(x, y));
        }
        src.close();
        s4 = sc(4, w);
        s12 = sc(12, w);
        // 镜像展开右腿贴图到左腿区域
        copyMirrored(dst, sc(4, w), sc(16, w), sc(20, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(8, w), sc(16, w), sc(24, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(0, w), sc(20, w), sc(24, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(4, w), sc(20, w), sc(20, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(8, w), sc(20, w), sc(16, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(12, w), sc(20, w), sc(28, w), sc(52, w), s4, s12);
        // 镜像展开右臂贴图到左臂区域
        copyMirrored(dst, sc(44, w), sc(16, w), sc(36, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(48, w), sc(16, w), sc(40, w), sc(48, w), s4, s4);
        copyMirrored(dst, sc(40, w), sc(20, w), sc(40, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(44, w), sc(20, w), sc(36, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(48, w), sc(20, w), sc(32, w), sc(52, w), s4, s12);
        copyMirrored(dst, sc(52, w), sc(20, w), sc(44, w), sc(52, w), s4, s12);
        hatX0 = sc(32, w);
        hatX1 = sc(64, w);
        hatY1 = sc(32, w);
        for (int y = 0; y < hatY1 && !hasHatTransparency; y++) {
            for (int x = hatX0; x < hatX1; x++) {
                // 检查帽层是否已有透明像素
                if (((dst.getPixelRGBA(x, y) >>> 24) & 255) < 128) {
                    hasHatTransparency = true;
                    break;
                }
            }
        }
        // 旧版不带透明通道的帽子层按原版规则整块清为透明，防止遮挡头顶
        if (!hasHatTransparency) {
            for (int y = 0; y < hatY1; y++) {
                for (int x = hatX0; x < hatX1; x++) dst.setPixelRGBA(x, y, dst.getPixelRGBA(x, y) & 0x00ffffff);
            }
        }
        // 恢复旧版皮肤基础区域的不透明度，帽子与衣物外层仍保留透明遮罩
        opaque(dst, 0, 0, 32, 16);
        opaque(dst, 0, 16, 64, 32);
        opaque(dst, 16, 48, 48, 64);
        return dst;
    }

    // 按逻辑皮肤区域补齐透明度，保持原有颜色通道
    private static void opaque(NativeImage image, int x0, int y0, int x1, int y1) {
        int width = image.getWidth();

        // 将基础区域边界映射到实际纹理分辨率
        for (int y = sc(y0, width); y < sc(y1, width); y++) {
            for (int x = sc(x0, width); x < sc(x1, width); x++) {
                // 只设置透明度字节，保留镜像后的原始颜色
                image.setPixelRGBA(x, y, image.getPixelRGBA(x, y) | 0xff000000);
            }
        }
    }

    // 对任意分辨率 NativeImage 的逻辑 UV 单元做 Alpha 加权平均采样并转换为 ARGB 字节序
    static int sampleArgb(NativeImage image, int x, int y, int width, int height) {
        int iw;
        int ih;
        int x0;
        int x1;
        int y0;
        int y1;
        int maxA = 0;
        int argb;
        int a;
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;
        long aWeight = 0L;

        if (image == null || image.format() != NativeImage.Format.RGBA) return 0;
        iw = image.getWidth();
        ih = image.getHeight();
        if (x < 0 || y < 0 || x >= width || y >= height || iw <= 0 || ih <= 0) return 0;
        // 将逻辑 UV 单元格映射到贴图真实像素范围
        x0 = x * iw / width;
        x1 = Math.min(iw, Math.max(x0 + 1, (x + 1) * iw / width));
        y0 = y * ih / height;
        y1 = Math.min(ih, Math.max(y0 + 1, (y + 1) * ih / height));
        if (x0 >= x1 || y0 >= y1) return 0;
        if (x1 == x0 + 1 && y1 == y0 + 1) return swapRedBlue(image.getPixelRGBA(x0, y0));
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                argb = swapRedBlue(image.getPixelRGBA(px, py));
                // 提取采样权重并剔除透明边缘
                a = argb >>> 24;
                if (a >= SoilLayer.Const.MIN_ALPHA) {
                    if (a > maxA) maxA = a;
                    // 按 Alpha 权重累加三通道颜色
                    rSum += (long) ((argb >> 16) & 255) * a;
                    gSum += (long) ((argb >> 8) & 255) * a;
                    bSum += (long) (argb & 255) * a;
                    aWeight += a;
                }
            }
        }
        if (aWeight == 0L) return 0;
        // 将加权均值与最大不透明度组合为 ARGB 颜色
        return (maxA << 24)
            | ((int) (rSum / aWeight) << 16)
            | ((int) (gSum / aWeight) << 8)
            | (int) (bSum / aWeight);
    }

    // 按 Porter-Duff 规则将上层血渍叠加在普通灰尘之上并打包为 ARGB，无污渍返回零
    public static int compositeArgb(float baseDepth, int baseTint, float overlayDepth, int overlayTint) {
        int alpha;
        int combinedTint;
        float safeBase = Float.isFinite(baseDepth) && baseDepth > 0.0f ? Math.min(1.0f, baseDepth) : 0.0f;
        float safeOverlay = Float.isFinite(overlayDepth) && overlayDepth > 0.0f ? Math.min(1.0f, overlayDepth) : 0.0f;
        float combinedDepth;

        if (safeBase <= 0.0f && safeOverlay <= 0.0f) return 0;
        // 血渍覆盖灰尘时按标准 Porter-Duff 公式合成总覆盖深度与混色
        combinedDepth = safeOverlay + safeBase * (1.0f - safeOverlay);
        combinedTint = safeBase <= 0.0f
            ? (overlayTint & 0xffffff)
            : safeOverlay <= 0.0f
                ? (baseTint & 0xffffff)
                : SoilLayer.mix(baseTint, overlayTint, safeOverlay / combinedDepth);
        // 将合成深度量化为非零可见透明度字节
        alpha = Math.max(1, Math.min(255, Math.round(combinedDepth * 255.0f)));
        // 将透明度字节与合成色彩重新打包为 ARGB
        return (alpha << 24) | combinedTint;
    }

    // 复用画布时从当前原皮重新合成普通灰尘层
    public static void composeSkin(NativeImage source, NativeImage target, SoilState state) {
        composeSkin(source, target, state, null);
    }

    // 复用画布时从当前原皮一次性合成普通灰尘与叠加血渍层，避免多次上传或残留旧染色
    public static void composeSkin(NativeImage source, NativeImage target, SoilState ordinary, SoilState overlay) {
        LegPixel pixel;

        target.copyFrom(source);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            pixel = LegPixel.ALL.get(i);
            // 将腿部逻辑像素映射到皮肤内外层各自的纹理坐标并一次性混色
            blend(
                target,
                pixel.skinU(false),
                pixel.skinV(false),
                ordinary == null ? null : ordinary.inner,
                overlay == null ? null : overlay.inner,
                i
            );
            blend(
                target,
                pixel.skinU(true),
                pixel.skinV(true),
                ordinary == null ? null : ordinary.outer,
                overlay == null ? null : overlay.outer,
                i
            );
        }
    }

    // 将单个逻辑像素的灰尘与叠层污渍按 Porter-Duff 规则写入目标皮肤贴图全部子像素
    private static void blend(NativeImage image, int u, int v, SoilLayer ordinary, SoilLayer overlay, int i) {
        int x0;
        int x1;
        int y0;
        int y1;
        int original;
        int combinedTint;
        int mixed;
        float baseDepth = ordinary != null && ordinary.dirty(i) && ordinary.exists(i) ? Math.min(1.0f, ordinary.depth[i]) : 0.0f;
        float overlayDepth = overlay != null && overlay.dirty(i) && overlay.exists(i) ? Math.min(1.0f, overlay.depth[i]) : 0.0f;
        float combinedDepth;

        if (baseDepth <= 0.0f && overlayDepth <= 0.0f) return;
        // 计算上层血渍覆盖普通灰尘后的有效浓度与混合色调
        combinedDepth = overlayDepth + baseDepth * (1.0f - overlayDepth);
        combinedTint = baseDepth <= 0.0f
            ? overlay.tint[i]
            : overlayDepth <= 0.0f
                ? ordinary.tint[i]
                : SoilLayer.mix(ordinary.tint[i], overlay.tint[i], overlayDepth / combinedDepth);
        // 将逻辑 UV 单元格映射到贴图子像素矩形
        x0 = u * image.getWidth() / 64;
        x1 = Math.min(image.getWidth(), Math.max(x0 + 1, (u + 1) * image.getWidth() / 64));
        y0 = v * image.getHeight() / 64;
        y1 = Math.min(image.getHeight(), Math.max(y0 + 1, (v + 1) * image.getHeight() / 64));
        for (int y = y0; y < y1; y++) {
            for (int x = x0; x < x1; x++) {
                original = swapRedBlue(image.getPixelRGBA(x, y));
                if ((original >>> 24) != 0) {
                    // 保留原像素透明度，按合成污渍深度混合底色与污渍色调
                    mixed = (original & 0xff000000) | SoilLayer.mix(original, combinedTint, combinedDepth);
                    image.setPixelRGBA(x, y, swapRedBlue(mixed));
                }
            }
        }
    }
}
