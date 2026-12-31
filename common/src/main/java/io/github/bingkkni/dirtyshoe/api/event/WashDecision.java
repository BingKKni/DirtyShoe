package io.github.bingkkni.dirtyshoe.api.event;

// 清洗策略钩子返回的放行倍率或取消决策
public record WashDecision(boolean cancelled, double multiplier) {
    // 预设清洗决策与倍率上限常量
    public static final class Const {
        public static final double MAX_MULTIPLIER = 1000.0; // 单次清洗钩子允许的倍率上限
        public static final WashDecision DEFAULT = new WashDecision(false, 1.0); // 保持原倍率放行清洗
        public static final WashDecision CANCEL = new WashDecision(true, 0.0); // 取消本次清洗并重置步距会话

        private Const() {}
    }

    // 规范化非有限或非正倍率决策为取消清洗
    public WashDecision {
        if (cancelled || !Double.isFinite(multiplier) || multiplier <= 0.0) {
            cancelled = true;
            multiplier = 0.0;
        } else {
            multiplier = Math.min(Const.MAX_MULTIPLIER, multiplier);
        }
    }

    // 构造按指定倍率缩放的清洗决策，非有限或非正值转为取消
    public static WashDecision scale(double multiplier) {
        return !Double.isFinite(multiplier) || multiplier <= 0.0 ? Const.CANCEL : new WashDecision(false, multiplier);
    }
}
