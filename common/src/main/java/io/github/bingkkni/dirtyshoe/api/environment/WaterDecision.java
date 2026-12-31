package io.github.bingkkni.dirtyshoe.api.environment;

// 单格水体清水或浑水分类决策
public record WaterDecision(int mode, int waterColor) {
    // 水体分类覆盖模式常量
    public static final class Mode {
        public static final int DEFAULT = 0; // 保持原版与服务端配置默认判定
        public static final int CLEAN = 1; // 强制视作清水
        public static final int DIRTY = 2; // 强制视作浑水并使用指定颜色

        private Mode() {}
    }

    // 默认决策与颜色掩码常量
    public static final class Const {
        public static final int RGB_MASK = 0xffffff; // 保留 RGB 低位通道的掩码
        public static final WaterDecision DEFAULT = new WaterDecision(Mode.DEFAULT, 0); // 不覆写默认分类的决策

        private Const() {}
    }

    // 规范化模式枚举并掩码浑水颜色通道
    public WaterDecision {
        if (mode != Mode.CLEAN && mode != Mode.DIRTY) {
            mode = Mode.DEFAULT;
            waterColor = 0;
        } else if (mode == Mode.CLEAN) {
            waterColor = 0;
        } else {
            // 仅保留有效 RGB 通道位
            waterColor &= Const.RGB_MASK;
        }
    }

    // 构造强制清水分类决策
    public static WaterDecision clean() {
        return new WaterDecision(Mode.CLEAN, 0);
    }

    // 构造强制浑水及沉积色分类决策
    public static WaterDecision dirty(int rgb) {
        return new WaterDecision(Mode.DIRTY, rgb);
    }
}
