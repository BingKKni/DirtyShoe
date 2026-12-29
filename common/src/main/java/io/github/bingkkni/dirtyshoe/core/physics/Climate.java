package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;

// 环境潮湿与干燥状态机，计算水、雨、雪、岩浆、维度及手动指令对沾灰倍率的影响
public final class Climate {
    // 气候步进周期、增长衰减速率与上限常量
    public static final class Const {
        public static final int MAX_LEVEL = 255; // 展示与指令允许的最高效果等级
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
        public static final double MAX_DURATION = 31536000.0; // 有限指令时长上限，保证逐帧扣减仍有足够精度
        private static final double TIME_EPSILON = 1e-9; // 时钟边界容差
        public static final double DIMENSION_EPSILON = 1e-6; // 维度持续干燥判定容差
        public static final double MAX_WET = MAX_LEVEL * TICK_INTERVAL; // 快照可表示的最大潮湿强度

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
        double dryManualRemaining,
        double dimensionWetValue,
        double dimensionDryValue,
        boolean wetManualHideParticles,
        boolean dryManualHideParticles,
        double rainDecay
    ) {
        // 判断是否存在常驻维度潮湿源
        public boolean dimensionWet() {
            return dimensionWetValue > 0.0;
        }

        // 判断是否存在常驻维度干燥源
        public boolean dimensionDry() {
            return dimensionDryValue > 0.0;
        }

        // 检查线上与持久化气候字段的业务范围，不接受异常时钟相位
        public boolean valid() {
            return Double.isFinite(waterAge) && waterAge >= 0.0
                && dimensionWetValue >= 0.0 && dimensionWetValue <= Const.MAX_WET
                && dimensionDryValue >= 0.0 && dimensionDryValue <= 1.0
                && rainDecay >= 0.0 && rainDecay <= Const.MAX_WET
                && rainBonus >= 0.0 && rainBonus <= Const.MAX_WET
                && snowBonus >= 0.0 && snowBonus <= 1.0 && lavaProtection >= 0.0 && lavaProtection <= 1.0
                && interval >= 0.0 && interval < Const.TICK_INTERVAL
                && activity > 0.0 && activity <= Const.MOVING_ACTIVITY
                && automaticWet >= 0.0 && automaticWet <= Const.MAX_WET
                && automaticDry >= 0.0 && automaticDry <= 1.0
                && wet >= 0.0 && wet <= Const.MAX_LEVEL * Const.TICK_INTERVAL && dry >= 0.0 && dry <= 1.0
                && (!wetManualHideParticles || wetManualLevel > 0) && (!dryManualHideParticles || dryManualLevel > 0)
                && Manual.valid(wetManualLevel, wetManualRemaining) && Manual.valid(dryManualLevel, dryManualRemaining);
        }
    }

    // 指令手动施加的潮湿或干燥效果状态
    public static final class Manual {
        public int level;
        public double remaining;
        public boolean hideParticles;

        // 指令和快照统一限制非永久时长
        public static boolean validDuration(double duration) {
            return duration == Const.PERMANENT || duration > 0.0 && duration <= Const.MAX_DURATION;
        }

        // 空效果不能携带计时，永久效果只接受协议约定的标记
        public static boolean valid(int level, double duration) {
            return level == 0 ? duration == 0.0 : level > 0 && level <= Const.MAX_LEVEL && validDuration(duration);
        }

        // 设置手动效果等级与持续秒数，等级归零时同步清除剩余时长
        public void set(int level, double duration, boolean hideParticles) {
            this.level = valid(level, duration) ? level : 0;
            this.hideParticles = this.level > 0 && hideParticles;
            this.remaining = this.level == 0 ? 0.0 : duration;
        }

        // 推进非永久手动效果倒计时并在归零时自动清除
        public void tick(double dt) {
            if (level != 0 && remaining >= 0.0 && dt > 0.0 && Double.isFinite(dt)) {
                // 手动效果按真实时间扣减，不套用环境活跃系数
                remaining -= dt;
                if (remaining <= Const.TIME_EPSILON) {
                    set(0, 0.0, false);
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
    private double rainDecay = Const.RAIN_DECAY;
    public double automaticWet;
    public double automaticDry;
    public double wet;
    public double dry;
    private double dimensionWetValue;
    private double dimensionDryValue;
    private boolean wasWater;
    private boolean wasLava;
    private boolean wasRain;
    private boolean wasSnow;
    public final Manual wetCommand = new Manual();
    public final Manual dryCommand = new Manual();

    // 推进气候状态机一步，更新淋雨、踩雪、离水残留与岩浆干燥防护值
    public void tick(
        double seconds,
        boolean water,
        boolean lava,
        boolean dirtyWater,
        double rain,
        double dimensionWet,
        double dimensionDry,
        boolean moving,
        double snow,
        RainSettings settings
    ) {
        double steps;
        double change;
        double cap;
        boolean thunder;

        if (!Double.isFinite(seconds) || seconds <= 0.0 || !Double.isFinite(rain)
                || !(dimensionWet >= 0.0 && dimensionWet <= Const.MAX_WET)
                || !(dimensionDry >= 0.0 && dimensionDry <= 1.0) || !(snow >= 0.0 && snow <= 1.0)) return;
        activity = moving ? Const.MOVING_ACTIVITY : Const.STATIONARY_ACTIVITY;
        this.dimensionWetValue = dimensionWet;
        this.dimensionDryValue = dimensionDry;
        rainDecay = settings.rainWetDecay;
        wetCommand.tick(seconds);
        dryCommand.tick(seconds);
        // 浸水与刚离水时保持残留起点，离水后累加有效衰减时间
        waterAge = water || wasWater ? 0.0 : Math.min(Double.MAX_VALUE, waterAge + seconds * activity);
        snowBonus = Math.max(snowBonus, snow);
        // 直接取余保留共享时钟相位，避免极大时长逐步相减失去精度
        steps = Math.floor(seconds / Const.TICK_INTERVAL);
        interval += seconds % Const.TICK_INTERVAL;
        if (interval + Const.TIME_EPSILON >= Const.TICK_INTERVAL) {
            // 仅对小数余量进位，避免超大步长吞掉旧相位
            interval = Math.max(0.0, interval - Const.TICK_INTERVAL);
            steps++;
        }
        if (steps > 0.0) {
            // 同一环境内各分量单调接近目标，合并所有有效步长后只需钳制一次
            change = Math.min(Double.MAX_VALUE, steps) * activity;
            thunder = rain >= 1.0;
            cap = thunder ? settings.thunderWetCap : rain > 0.0 ? settings.rainWetCap : 0.0;
            // 雷暴转小雨时从上方向普通雨量上限回落
            rainBonus = rainBonus > cap
                ? Math.max(cap, rainBonus - rainDecay * change)
                : Math.min(cap, rainBonus + (thunder ? settings.thunderWetGain : settings.rainWetGain) * change);
            // 离雪或进入低湿雪层时保留渐退过程
            snowBonus = Math.max(snow, snowBonus - Const.SNOW_DECAY * change);
            // 岩浆中累积防护，离开后按介质衰减
            lavaProtection = lava
                ? Math.min(1.0, lavaProtection + Const.LAVA_GAIN * change)
                : Math.max(0.0, lavaProtection - (water ? Const.LAVA_DECAY_WATER : Const.LAVA_DECAY_AIR) * change);
        }
        // 取浑水、踩雪、降雨、出水残留与维度湿度的最大值作为自动潮湿值
        automaticWet = Math.max(
            Math.max(dirtyWater ? Const.DIRTY_WATER_WET : 0.0, snowBonus),
            Math.max(dimensionWet, Math.max(rainBonus, decay(waterAge, Const.WATER_INITIAL_WET)))
        );
        // 维度干燥度与岩浆干燥防护合成最终自动干燥度
        automaticDry = 1.0 - (1.0 - dimensionDry) * (1.0 - lavaProtection);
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
        // 手动湿度强化沉积，干燥按比例抵消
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
        double permanentStrength;
        Manual manual = wetEffect ? wetCommand : dryCommand;

        // 仅比较仍活跃的永久源强度，离水和离浆残留不作为常驻维度源
        permanentStrength = wetEffect
            ? Math.max(dimensionWetValue, Math.max(wasWater ? Const.WATER_INITIAL_WET : 0.0,
                Math.max(wasRain ? rainBonus : 0.0, Math.max(wasSnow ? snowBonus : 0.0,
                    rainBonus > 0.0 && rainDecay <= Const.TIME_EPSILON ? rainBonus : 0.0))))
            : wasLava ? automaticDry : dimensionDryValue;
        // 永久环境源优先于同强度或更弱的有限手动效果
        if (permanentStrength > 0.0 && permanentStrength >= system - 1e-8
                && manual.level * Const.TICK_INTERVAL <= permanentStrength + 1e-8) return Const.PERMANENT;
        // 环境源离开后，同强度手动效果继续显示自己的剩余时长
        if (manual.level > 0 && manual.level * Const.TICK_INTERVAL >= system - 1e-8) return manual.remaining;
        if (permanentStrength > 0.0) return Const.PERMANENT;
        if (wetEffect) {
            if (wasRain || wasSnow || (wasWater && automaticWet >= 0.5)) return Const.PERMANENT;
            if (rainBonus > 0.0 && rainDecay <= Const.TIME_EPSILON) return Const.PERMANENT;
            // 取离水残留、降雨与积雪三者中最后消散的时长
            return Math.max(
                Math.max(0.0, Const.WATER_DECAY_SECONDS - waterAge),
                Math.max(recoveryTime(rainBonus, rainDecay), recoveryTime(snowBonus, Const.SNOW_DECAY))
            );
        }
        return recoveryTime(lavaProtection, wasWater ? Const.LAVA_DECAY_WATER : Const.LAVA_DECAY_AIR);
    }

    // 结合当前共享时钟相位估算某项衰减值归零所需秒数
    private double recoveryTime(double value, double step) {
        // 先算剩余衰减步数，再扣除当前时钟周期已经走过的时间
        return value <= 0.0
            ? 0.0
            : Math.max(0.0, Math.ceil(value / step - 1e-9) * Const.TICK_INTERVAL - interval);
    }

    // 取环境自动值与手动指令值的较大者，刷新当前生效的潮湿/干燥系数
    public void refresh() {
        // 将手动等级折算为系数并与环境自动值取较大值
        wet = Math.max(automaticWet, wetCommand.level * Const.TICK_INTERVAL);
        dry = Math.max(automaticDry, Math.min(1.0, dryCommand.level * Const.TICK_INTERVAL));
    }

    // 手动隐藏覆盖全部环境水花
    public int wetParticleLevel() {
        if (wetCommand.level > 0 && wetCommand.hideParticles) return 0;
        // 取较强的潮湿等级并限制粒子负载
        return Math.min(WetParticleModel.Const.MAX_LEVEL, Math.max(level(automaticWet), wetCommand.level));
    }

    // 导出当前全部气候字段为不可变快照
    public Snapshot snapshot() {
        return new Snapshot(
            waterAge, rainBonus, snowBonus, lavaProtection, interval, activity,
            wasWater, wasLava, wasRain, wasSnow, automaticWet, automaticDry, wet, dry,
            wetCommand.level, wetCommand.remaining, dryCommand.level, dryCommand.remaining,
            dimensionWetValue, dimensionDryValue, wetCommand.hideParticles, dryCommand.hideParticles, rainDecay
        );
    }

    // 从快照完整恢复所有内部计时器与状态标志
    public void restore(Snapshot s) {
        if (s == null || !s.valid()) s = new Climate().snapshot();
        dimensionWetValue = s.dimensionWetValue();
        dimensionDryValue = s.dimensionDryValue();
        waterAge = s.waterAge();
        rainBonus = s.rainBonus();
        rainDecay = s.rainDecay();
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
        wetCommand.set(s.wetManualLevel(), s.wetManualRemaining(), s.wetManualHideParticles());
        dryCommand.set(s.dryManualLevel(), s.dryManualRemaining(), s.dryManualHideParticles());
    }

    // 重置气候状态为初始清爽状态
    public void clear() {
        restore(new Climate().snapshot());
    }
}
