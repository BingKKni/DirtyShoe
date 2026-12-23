package io.github.bingkkni.dirtyshoe.core.physics;

// 环境潮湿与干燥状态机，计算水、雨、雪、岩浆、维度及手动指令对沾灰倍率的影响
public final class Climate {
    // 气候步进周期、增长衰减速率与上限常量
    public static final class Const {
        public static final double INITIAL_WATER_AGE = 1000.0; // 初始离水时长，保证开局无出水残留潮湿
        public static final double TICK_INTERVAL = 0.25; // 共享气候结算时钟步长（秒）
        public static final double WATER_DECAY_SECONDS = 60.0; // 离开水体后潮湿完全消散所需有效秒数
        public static final double WATER_INITIAL_WET = 0.75; // 刚离开水体瞬间的初始潮湿加成
        public static final double DIRTY_WATER_WET = 0.5; // 踩在浑水中提供的保底潮湿加成
        public static final double RAIN_CAP = 1.0; // 普通降雨潮湿加成上限
        public static final double THUNDER_CAP = 1.25; // 雷暴降雨潮湿加成上限
        public static final double RAIN_GAIN = 0.03; // 普通降雨每步增加的潮湿量
        public static final double THUNDER_GAIN = 0.04; // 雷暴每步增加的潮湿量
        public static final double RAIN_DECAY = 0.015; // 避雨后每步衰减的降雨潮湿量
        public static final double SNOW_DECAY = 0.025; // 离雪后每步衰减的积雪潮湿量
        public static final double LAVA_GAIN = 0.15; // 岩浆中每步增加的干燥防护量
        public static final double LAVA_DECAY_AIR = 0.03; // 离开岩浆后空气中每步衰减的干燥量
        public static final double LAVA_DECAY_WATER = 0.125; // 入水淬灭岩浆干燥的每步衰减量
        public static final double MOVING_ACTIVITY = 1.0; // 移动状态下的气候变化活跃系数
        public static final double STATIONARY_ACTIVITY = 0.3; // 静止状态下的气候变化活跃系数
        public static final double PERMANENT = -1.0; // 表示持续中或永久效果的剩余时长标记
        public static final int MAX_LEVEL = 255; // 展示与指令允许的最高效果等级

        private Const() {}
    }

    // 气候状态完整快照，用于持久化与网络同步
    public record Snapshot(
        double waterAge,
        double rainBonus,
        double snowBonus,
        double lavaProtection,
        double interval,
        double activity,
        boolean wasWater,
        boolean wasLava,
        boolean wasRain,
        boolean wasSnow,
        double automaticWet,
        double automaticDry,
        double wet,
        double dry,
        int wetManualLevel,
        double wetManualRemaining,
        int dryManualLevel,
        double dryManualRemaining
    ) {}

    // 指令手动施加的潮湿或干燥效果状态
    public static final class Manual {
        public int level;
        public double remaining;

        // 设置手动效果等级与持续秒数，等级归零时同步清除剩余时长
        public void set(int level, double duration) {
            this.level = level;
            this.remaining = level == 0 ? 0.0 : duration;
        }

        // 推进非永久手动效果倒计时并在归零时自动清除
        public void tick(double dt) {
            if (level != 0 && remaining >= 0.0) {
                remaining -= dt;
                if (remaining <= 0.0) {
                    level = 0;
                    remaining = 0.0;
                }
            }
        }
    }

    private double waterAge = Const.INITIAL_WATER_AGE;
    private double rainBonus;
    private double snowBonus;
    private double lavaProtection;
    private double interval;
    private double activity = Const.MOVING_ACTIVITY;
    private boolean wasWater;
    private boolean wasLava;
    private boolean wasRain;
    private boolean wasSnow;
    public double automaticWet;
    public double automaticDry;
    public double wet;
    public double dry;
    public final Manual wetCommand = new Manual();
    public final Manual dryCommand = new Manual();

    // 推进气候状态机一步，更新淋雨、踩雪、离水残留与岩浆干燥防护值
    public void tick(
        double seconds,
        boolean water,
        boolean lava,
        boolean dirtyWater,
        double rain,
        double dimension,
        boolean moving,
        double snow
    ) {
        double cap;
        boolean thunder;

        // 静止态下降低所有环境潮湿/干燥变化与蒸发速率
        activity = moving ? Const.MOVING_ACTIVITY : Const.STATIONARY_ACTIVITY;
        wetCommand.tick(seconds);
        dryCommand.tick(seconds);
        // 刚离开水体时重置离水计时，否则按活跃系数推进蒸发时长
        if (wasWater && !water) waterAge = 0.0;
        else waterAge += seconds * activity;
        if (snow > 0.0 && snowBonus < snow) snowBonus = snow;
        // 跨环境过渡共享同一气候时钟相位，不因环境切换重置步进计时器
        interval += seconds;
        while (interval + 1e-9 >= Const.TICK_INTERVAL) {
            // 扣除一个气候时钟周期并推进各项环境加成与衰减
            interval = Math.max(0.0, interval - Const.TICK_INTERVAL);
            if (rain > 0.0) {
                thunder = rain >= 1.0;
                cap = thunder ? Const.THUNDER_CAP : Const.RAIN_CAP;
                // 降雨加成向当前天气上限平滑靠拢（雷转小雨时缓慢回落）
                rainBonus = rainBonus > cap
                    ? Math.max(cap, rainBonus - Const.RAIN_DECAY * activity)
                    : Math.min(cap, rainBonus + (thunder ? Const.THUNDER_GAIN : Const.RAIN_GAIN) * activity);
            } else {
                // 停雨后降雨潮湿加成按活跃系数逐步衰减
                rainBonus = Math.max(0.0, rainBonus - Const.RAIN_DECAY * activity);
            }
            if (snow > 0.0) {
                // 从高潮湿雪层进入低潮湿雪层时平滑回落至目标值
                snowBonus = snowBonus > snow ? Math.max(snow, snowBonus - Const.SNOW_DECAY * activity) : snow;
            } else {
                // 离雪后踩雪潮湿加成按活跃系数逐步衰减
                snowBonus = Math.max(0.0, snowBonus - Const.SNOW_DECAY * activity);
            }
            // 岩浆中逐步积累干燥防护，离浆后按是否入水选择不同衰减速度
            lavaProtection = lava
                ? Math.min(1.0, lavaProtection + Const.LAVA_GAIN * activity)
                : Math.max(0.0, lavaProtection - (water ? Const.LAVA_DECAY_WATER : Const.LAVA_DECAY_AIR) * activity);
        }
        // 取浑水、踩雪、降雨与出水残留四者最大值作为自动潮湿值
        automaticWet = Math.max(
            Math.max(dirtyWater ? Const.DIRTY_WATER_WET : 0.0, snowBonus),
            Math.max(rainBonus, decay(waterAge, Const.WATER_INITIAL_WET))
        );
        // 维度基础湿度与岩浆干燥防护合成最终自动干燥度
        automaticDry = 1.0 - dimension * (1.0 - lavaProtection);
        refresh();
        wasWater = water;
        wasLava = lava;
        wasRain = rain > 0.0;
        wasSnow = snow > 0.0;
    }

    // 计算普通地面行走时的综合潮湿/干燥沾灰倍率
    public double ordinaryMultiplier(double ground) {
        // 潮湿时按非线性增强地面沾灰系数，再乘以干燥减免因子
        return (wet > 0.0 ? 1.0 + wet * ground * (1.0 + wet) : ground) * (1.0 - dry);
    }

    // 计算浑水浸染倍率（仅受手动潮湿与干燥影响，不受自然雨雪驱动）
    public double stainMultiplier() {
        return (1.0 + wetCommand.level * Const.TICK_INTERVAL) * (1.0 - dry);
    }

    // 判断当前是否处于湿润状态（湿润环境下跳跃不抖落干浮尘）
    public boolean moist(boolean water, double rain) {
        return water || rain > 0.0 || wet > 0.0;
    }

    // 将连续潮湿或干燥系数换算为状态图标展示等级
    public static int level(double change) {
        // 按每档步长向上取整并限制在合法等级区间
        return Math.min(Const.MAX_LEVEL, Math.max(0, (int) Math.ceil(change * 4.0 - 1e-9)));
    }

    // 计算离开水体后的三段式连续线性衰减曲线
    public static double decay(double age, double initial) {
        if (initial <= 0.0 || age >= Const.WATER_DECAY_SECONDS) return 0.0;
        // 第一阶段快速滴水回落
        if (age < 3.0) return initial + (0.5 - initial) * Math.max(0.0, age) / 3.0;
        // 第二阶段中速蒸发回落
        if (age < 15.0) return 0.5 - 0.2 * (age - 3.0) / 12.0;
        // 第三阶段缓慢风干直至归零
        return 0.3 * (Const.WATER_DECAY_SECONDS - age) / 45.0;
    }

    // 估算当前潮湿或干燥效果的剩余持续秒数（持续中返回永久标记）
    public double remaining(boolean wetEffect) {
        double system = wetEffect ? automaticWet : automaticDry;
        Manual manual = wetEffect ? wetCommand : dryCommand;

        if (manual.level > 0 && manual.level * Const.TICK_INTERVAL >= system - 1e-8) return manual.remaining;
        if (wetEffect) {
            if (wasRain || wasSnow || (wasWater && automaticWet >= 0.5)) return Const.PERMANENT;
            // 取离水残留、降雨与积雪三者中最后消散的时长
            return Math.max(
                Math.max(0.0, Const.WATER_DECAY_SECONDS - waterAge) / activity,
                Math.max(recoveryTime(rainBonus, Const.RAIN_DECAY), recoveryTime(snowBonus, Const.SNOW_DECAY))
            );
        }
        if (wasLava || automaticDry > lavaProtection + 0.0001) return Const.PERMANENT;
        return recoveryTime(lavaProtection, wasWater ? Const.LAVA_DECAY_WATER : Const.LAVA_DECAY_AIR);
    }

    // 结合当前共享时钟相位估算某项衰减值归零所需秒数
    private double recoveryTime(double value, double step) {
        // 先算剩余衰减步数，再扣除当前时钟周期已经走过的时间
        return value <= 0.0
            ? 0.0
            : Math.max(0.0, Math.ceil(value / (step * activity) - 1e-9) * Const.TICK_INTERVAL - interval);
    }

    // 取环境自动值与手动指令值的较大者，刷新当前生效的潮湿/干燥系数
    public void refresh() {
        // 将手动等级折算为系数并与环境自动值取较大值
        wet = Math.max(automaticWet, wetCommand.level * Const.TICK_INTERVAL);
        dry = Math.max(automaticDry, Math.min(1.0, dryCommand.level * Const.TICK_INTERVAL));
    }

    // 导出当前全部气候字段为不可变快照
    public Snapshot snapshot() {
        return new Snapshot(
            waterAge, rainBonus, snowBonus, lavaProtection, interval, activity,
            wasWater, wasLava, wasRain, wasSnow, automaticWet, automaticDry, wet, dry,
            wetCommand.level, wetCommand.remaining, dryCommand.level, dryCommand.remaining
        );
    }

    // 从快照完整恢复所有内部计时器与状态标志
    public void restore(Snapshot s) {
        waterAge = s.waterAge();
        rainBonus = s.rainBonus();
        snowBonus = s.snowBonus();
        lavaProtection = s.lavaProtection();
        interval = s.interval();
        activity = s.activity();
        wasWater = s.wasWater();
        wasLava = s.wasLava();
        wasRain = s.wasRain();
        wasSnow = s.wasSnow();
        automaticWet = s.automaticWet();
        automaticDry = s.automaticDry();
        wet = s.wet();
        dry = s.dry();
        wetCommand.level = s.wetManualLevel();
        wetCommand.remaining = s.wetManualRemaining();
        dryCommand.level = s.dryManualLevel();
        dryCommand.remaining = s.dryManualRemaining();
    }

    // 重置气候状态为初始清爽状态
    public void clear() {
        restore(new Climate().snapshot());
    }
}
