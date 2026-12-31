package io.github.bingkkni.dirtyshoe.core.physics;

// 描述新污渍落点的基础颜色、浮尘比例与初始浓度材质
public record StainMaterial(int tintRgb, float looseRatio, float initialDepth) {
    // 预置污渍材质常量
    public static final class Const {
        public static final StainMaterial DEFAULT_DUST = new StainMaterial(
            SoilLayer.Const.DEFAULT_TINT_RGB,
            SoilLayer.Const.LOOSE_RATIO,
            SoilLayer.Const.FIRST_HIT_DEPTH
        ); // 默认普通灰尘材质

        private Const() {}
    }

    // 规范化颜色掩码并钳制浮尘比例与初始浓度范围
    public StainMaterial {
        // 去除透明度通道，仅保留污渍 RGB 分量
        tintRgb &= 0xffffff;
        looseRatio = Float.isFinite(looseRatio) ? Math.max(0.0f, Math.min(1.0f, looseRatio)) : 0.0f;
        initialDepth = Float.isFinite(initialDepth)
            ? Math.max(SoilState.Const.MIN_MANUAL_DEPTH, Math.min(SoilLayer.Const.MAX_DEPTH, initialDepth))
            : SoilLayer.Const.FIRST_HIT_DEPTH;
    }
}
