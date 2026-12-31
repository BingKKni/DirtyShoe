package io.github.bingkkni.dirtyshoe.api.action;

// 服务端权威自定义彩色污渍施加参数
public record StainSpec(int rgb, int hits, double maxHeight, boolean floating, int targetMask) {
    // 污渍参数边界与颜色掩码常量
    public static final class Const {
        public static final int MAX_HITS = 4096; // 单次施加允许的最大命中次数
        public static final int RGB_MASK = 0xffffff; // 保留 RGB 低位通道的掩码
        public static final double MAX_HEIGHT = 12.0; // 腿部逻辑像素最大高度

        private Const() {}
    }

    // 污渍目标图层位掩码定义
    public static final class TargetMask {
        public static final int EXPOSED = 0; // 按像素外露优先级落到最外层
        public static final int SKIN = 1; // 作用于当前可见的皮肤层
        public static final int BOOTS = 2; // 作用于当前已穿戴靴子层
        public static final int LEGGINGS = 4; // 作用于当前已穿戴护腿层
        public static final int ALL_ACTIVE = SKIN | BOOTS | LEGGINGS; // 全部显式图层组合掩码

        private TargetMask() {}
    }

    // 规范化颜色通道、命中次数、高度上限与非法目标掩码
    public StainSpec {
        // 仅保留 RGB 有效通道位
        rgb &= Const.RGB_MASK;
        hits = Math.max(0, Math.min(Const.MAX_HITS, hits));
        maxHeight = Double.isFinite(maxHeight) ? Math.max(0.0, Math.min(Const.MAX_HEIGHT, maxHeight)) : Const.MAX_HEIGHT;
        // 含有未知位时统一回退为外露落点模式
        targetMask = (targetMask & ~TargetMask.ALL_ACTIVE) == 0 ? targetMask : TargetMask.EXPOSED;
    }
}
