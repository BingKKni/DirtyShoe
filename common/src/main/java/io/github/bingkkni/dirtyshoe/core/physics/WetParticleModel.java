package io.github.bingkkni.dirtyshoe.core.physics;

// 单个玩家的水花并发量与发射预算
public final class WetParticleModel {
    // 水花等级与步进参数
    public static final class Const {
        public static final int MAX_LEVEL = 5; // 水花等级上限
        public static final int PER_LEVEL = 1; // 每级增加的目标份数
        public static final double DISTANCE = 0.2; // 增档步距
        public static final double DECAY = 0.2; // 松键降档周期
        public static final double PERIOD = 0.3; // 每份水花补发周期
        private static final double EPSILON = 1e-9; // 浮点边界容差

        private Const() {}
    }

    private int active;
    private double distance;
    private double idle;
    private double budget;

    // 当前活跃份数
    public int activity() {
        return active;
    }

    // 根据输入状态推进活跃度并返回本步发射量
    public int step(double dtSeconds, double movedDistance, int wetParticleLevel, boolean inWater,
                    boolean swimming, boolean flying, boolean moveInputActive) {
        int target;
        int count;
        double limit;
        boolean starting = active == 0;

        if (inWater || swimming || wetParticleLevel <= 0) return reset();
        if (!Double.isFinite(dtSeconds) || dtSeconds <= 0.0) return 0;
        // 先封顶再换算并发份数
        target = Math.min(Const.MAX_LEVEL, wetParticleLevel) * Const.PER_LEVEL;
        // 按当前等级满额截断历史步距，保留上限以内的小数进度
        limit = target * Const.DISTANCE;
        distance = Math.min(distance, limit);
        active = Math.min(active, target);
        if (flying) {
            active = target;
            distance = limit;
            idle = 0.0;
        } else if (moveInputActive) {
            idle = 0.0;
            // 起步保底一份，后续按累计步距提升
            if (Double.isFinite(movedDistance)) distance += Math.max(0.0, movedDistance);
            distance = Math.min(distance, limit);
            // 将有效步距换算为整档活跃份数
            active = Math.max(1, (int) (distance / Const.DISTANCE + Const.EPSILON));
        } else {
            // 松键忽略惯性位移，按整段时间逐档扣减
            idle += dtSeconds;
            count = (int) (idle / Const.DECAY + Const.EPSILON);
            if (count >= active) return reset();
            // 扣除已结算的整档及对应空闲时间
            active -= count;
            idle -= count * Const.DECAY;
            // 仅实际降档时丢弃未满一档的步距
            if (count > 0) distance = active * Const.DISTANCE;
        }
        // 起步立即发射并保留后续小数预算，限制卡顿补发量
        budget += active * Math.min(dtSeconds / Const.PERIOD, 1.0);
        if (starting) budget = Math.max(1.0, budget);
        count = (int) (budget + Const.EPSILON);
        // 扣除本步已发射的整数份额
        budget -= count;
        return count;
    }

    // 清空水中或干燥时的残留预算
    private int reset() {
        active = 0;
        distance = idle = budget = 0.0;
        return 0;
    }
}
