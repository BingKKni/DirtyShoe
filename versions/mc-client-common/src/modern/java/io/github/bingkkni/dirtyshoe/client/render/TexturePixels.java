package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;

// 采用原生 ARGB 像素接口的高清材质采样
final class TexturePixels {
    private TexturePixels() {}

    // 将旧版 2:1 宽扁皮肤展开为正方形布局并镜像补全左腿与左臂 UV
    static NativeImage normalizeSkin(NativeImage src) {
        int w;
        int h;
        NativeImage square;

        if (src == null) return null;
        w = src.getWidth();
        h = src.getHeight();
        if (w <= 0 || h <= 0) {
            src.close();
            return null;
        }
        if (w != h * 2) return src;
        try {
            square = new NativeImage(w, w, true);
            square.fillRect(0, 0, w, w, 0);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) square.setPixel(x, y, src.getPixel(x, y));
            }
            copyLimbMirrored(src, square, w, 0, 16, 16, 48);
            copyLimbMirrored(src, square, w, 40, 16, 32, 48);
            return square;
        } finally {
            src.close();
        }
    }

    // 按标准四肢 UV 展开顺序将右肢六个面水平镜像复制到左肢目标区域
    private static void copyLimbMirrored(NativeImage src, NativeImage dst, int texSize, int srcU, int srcV, int dstU, int dstV) {
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV, dstU + 4, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV, dstU + 8, dstV, 4, 4);
        copyRectMirroredX(src, dst, texSize, srcU, srcV + 4, dstU + 8, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 4, srcV + 4, dstU + 4, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 8, srcV + 4, dstU, dstV + 4, 4, 12);
        copyRectMirroredX(src, dst, texSize, srcU + 12, srcV + 4, dstU + 12, dstV + 4, 4, 12);
    }

    // 按当前贴图分辨率缩放矩形 UV 并执行水平翻转逐像素拷贝
    private static void copyRectMirroredX(NativeImage src, NativeImage dst, int texSize, int su, int sv, int du, int dv, int uw, int vh) {
        // 将逻辑 64x64 坐标线性换算为实际贴图像素起点与宽高
        int sx0 = su * texSize / 64;
        int sy0 = sv * texSize / 64;
        int dx0 = du * texSize / 64;
        int dy0 = dv * texSize / 64;
        int pw = (su + uw) * texSize / 64 - sx0;
        int ph = (sv + vh) * texSize / 64 - sy0;

        for (int py = 0; py < ph; py++) {
            for (int px = 0; px < pw; px++) {
                // 水平翻转源矩形并保留原有透明度
                dst.setPixel(dx0 + (pw - 1 - px), dy0 + py, src.getPixel(sx0 + px, sy0 + py));
            }
        }
    }

    // 以透明度加权汇总逻辑纹理单元覆盖的有效像素
    static int sample(NativeImage image, int x, int y, int width, int height) {
        int iw = image.getWidth();
        int ih = image.getHeight();
        int x0;
        int x1;
        int y0;
        int y1;
        int maxA = 0;
        int p;
        int a;
        long aSum = 0L;
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;

        // 将逻辑 UV 单元格映射到贴图真实像素覆盖范围
        x0 = x * iw / width;
        x1 = Math.min(iw, Math.max(x0 + 1, (x + 1) * iw / width));
        y0 = y * ih / height;
        y1 = Math.min(ih, Math.max(y0 + 1, (y + 1) * ih / height));
        if (x0 < 0 || y0 < 0 || x0 >= iw || y0 >= ih) return 0;
        if (x1 - x0 == 1 && y1 - y0 == 1) return image.getPixel(x0, y0);
        for (int py = y0; py < y1; py++) {
            for (int px = x0; px < x1; px++) {
                p = image.getPixel(px, py);
                // 提取透明度并忽略不可见像素
                a = p >>> 24;
                if (a >= SoilLayer.Const.MIN_ALPHA) {
                    if (a > maxA) maxA = a;
                    // 以有效透明度总和归一化各通道
                    aSum += a;
                    // 按 Alpha 权重累加三通道颜色避免半透明边缘色差污染
                    rSum += (long) ((p >> 16) & 255) * a;
                    gSum += (long) ((p >> 8) & 255) * a;
                    bSum += (long) (p & 255) * a;
                }
            }
        }
        if (aSum == 0L) return image.getPixel(x0, y0);
        // 以最高透明度保留边缘遮罩并合成加权原色
        return (maxA << 24) | ((int) (rSum / aSum) << 16) | ((int) (gSum / aSum) << 8) | (int) (bSum / aSum);
    }
}
