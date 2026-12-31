package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;

// 环境潮湿与干燥状态机，计算水、雨、雪、热源、维度及手动指令对沾灰倍率的影响
public final class Climate {
    // 气候步进周期、增长衰减速率与上限常量
    public static final class Const {
        public static final int MAX_LEVEL = 255; // 展示与指令允许的最高效果等级
        public static final double INITIAL_WATER_AGE = 1000.0; // 初始离水时长，保证开局无出水残留潮湿
        public static final double TICK_INTERVAL = 0.25; // 共享气候结算时钟步长（秒）
        public static final double WATER_DECAY_SECONDS = 60.0; // 离开水体后潮湿完全消散所需有效秒数
        public static final double WATER_INITIAL_WET = 0.75; // 刚离开水体瞬间的初始潮湿加成
        public static final double DIRTY_WATER_WET = 0.5; // 踩在浑水中提供的保底潮湿加成
        public static final double RAIN_CAP = 0.75; // 普通降雨潮湿加成上限
        public static final double THUNDER_CAP = 0.75; // 雷暴降雨潮湿加成上限
        public static final double RAIN_GAIN = 0.005; // 普通降雨每步增加的潮湿量
        public static final double THUNDER_GAIN = 0.01; // 雷暴每步增加的潮湿量
        public static final double RAIN_DECAY = 0.001; // 避雨后每步衰减的降雨潮湿量
        public static final double SNOW_DECAY = 0.025; // 离雪后每步衰减的积雪潮湿量
        public static final double LAVA_GAIN = 0.6; // 岩浆中每步增加的干燥防护量
        public static final double LAVA_DECAY_AIR = 0.005; // 离开岩浆后空气中每步衰减的干燥量
        public static final double LAVA_DECAY_WATER = 0.225; // 入水淬灭岩浆干燥的每步衰减量
        public static final double LAVA_DECAY_SNOW = 0.12; // 雪地每步散失的岩浆余热
        public static final double LAVA_DECAY_RAIN = 0.08; // 普通降雨每步散失的岩浆余热
        public static final double LAVA_DECAY_THUNDER = 0.12; // 雷暴每步散失的岩浆余热
        public static final double FIRE_GAIN = 0.15; // 火焰中每步增加的干燥防护量
        public static final double FIRE_DECAY_AIR = 0.008; // 空气中每步散失的火焰余热
        public static final double FIRE_DECAY_WATER = 0.25; // 水中每步散失的火焰余热
        public static final double FIRE_DECAY_SNOW = 0.15; // 雪地每步散失的火焰余热
        public static final double FIRE_DECAY_RAIN = 0.10; // 普通降雨每步散失的火焰余热
        public static final double FIRE_DECAY_THUNDER = 0.15; // 雷暴每步散失的火焰余热
        public static final double DIMENSION_GAS_FACTOR = 0.7; // 维度气体相对直接接触的效力
        public static final double WATER_DRY_LAVA = 60.0; // 岩浆蒸发出水残留的倍率
        public static final double WATER_DRY_FIRE = 30.0; // 火焰烘干出水残留的倍率
        public static final double WATER_DRY_ON_FIRE = 20.0; // 着火烘干出水残留的倍率
        public static final double WET_DECAY_LAVA = 0.25; // 岩浆每步蒸发的雨雪湿度
        public static final double WET_DECAY_FIRE = 0.15; // 火焰每步烘干的雨雪湿度
        public static final double WET_DECAY_ON_FIRE = 0.10; // 着火每步烘干的雨雪湿度
        public static final double ON_FIRE_MIN_DRY = 0.5; // 着火时的最低自动干燥度
        public static final double MOVING_ACTIVITY = 1.0; // 移动状态下的气候变化活跃系数
        public static final double STATIONARY_ACTIVITY = 0.3; // 静止状态下的气候变化活跃系数
        public static final double PERMANENT = -1.0; // 表示持续中或永久效果的剩余时长标记
        public static final double MAX_DURATION = 31536000.0; // 有限指令时长上限，保证逐帧扣减仍有足够精度
        private static final double TIME_EPSILON = 1e-9; // 时钟边界容差
        private static final double SCOPED_EPSILON = 1e-9; // 临时气候有效最小强度阈值
        private static final double DECAY_EPSILON = 1e-7; // 强度衰减的相对容差
        // 扣除时钟累加误差，统一离水计时和湿度判定
        private static final double WATER_DECAY_BOUNDARY = WATER_DECAY_SECONDS - TIME_EPSILON; // 离水残留归零边界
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
        double rainDecay,
        double fireProtection,
        boolean wasFire,
        boolean wasOnFire,
        boolean wasThunder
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
                && fireProtection >= 0.0 && fireProtection <= 1.0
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

    // 腿脚接触与环境压制后的有效状态，结算和倒计时共用
    private record Environment(boolean water, boolean lava, boolean fire, boolean onFire, boolean dirtyWater,
                               boolean rain, boolean thunder, boolean snow, double dimensionWet, double dimensionDry) {
        // 直接接触热源时压制雨雪和维度潮湿
        boolean heat() {
            return lava || fire;
        }

        // 先判定腿脚介质，再处理侧边着火与维度气体，字段未变化时复用既有实例
        static Environment resolve(Environment previous, boolean water, boolean lava, boolean fire, boolean onFire,
                                   boolean dirtyWater, boolean rain, boolean thunder, boolean snow,
                                   double dimensionWet, double dimensionDry) {
            boolean activeWater = water && !lava;
            boolean activeFire = fire && !activeWater;
            boolean heat = lava || activeFire;
            boolean activeRain = rain && !heat;
            boolean activeOnFire = onFire && !activeWater && !activeRain;
            boolean activeDirtyWater = dirtyWater && !heat;
            boolean activeThunder = activeRain && thunder;
            boolean activeSnow = snow && !heat;

            if (previous != null
                    && previous.water == activeWater
                    && previous.lava == lava
                    && previous.fire == activeFire
                    && previous.onFire == activeOnFire
                    && previous.dirtyWater == activeDirtyWater
                    && previous.rain == activeRain
                    && previous.thunder == activeThunder
                    && previous.snow == activeSnow
                    && Double.compare(previous.dimensionWet, dimensionWet) == 0
                    && Double.compare(previous.dimensionDry, dimensionDry) == 0) {
                return previous;
            }
            // 水和露天雨压制着火，直接热源屏蔽雨雪与浑水
            return new Environment(activeWater, lava, activeFire, activeOnFire,
                activeDirtyWater, activeRain, activeThunder, activeSnow,
                dimensionWet, dimensionDry);
        }

        // 保留原始维度强度供存档，接触热源时临时屏蔽潮湿
        double effectiveDimensionWet() {
            return heat() ? 0.0 : dimensionWet;
        }

        // 入水时临时屏蔽维度干燥
        double effectiveDimensionDry() {
            return water ? 0.0 : dimensionDry;
        }

        // 取空气和各冷湿源中最强的岩浆冷却速率
        double lavaDecayRate() {
            return cooling(Const.LAVA_DECAY_AIR, Const.LAVA_DECAY_WATER, Const.LAVA_DECAY_SNOW,
                thunder ? Const.LAVA_DECAY_THUNDER : Const.LAVA_DECAY_RAIN);
        }

        // 取空气和各冷湿源中最强的火焰冷却速率
        double fireDecayRate() {
            return cooling(Const.FIRE_DECAY_AIR, Const.FIRE_DECAY_WATER, Const.FIRE_DECAY_SNOW,
                thunder ? Const.FIRE_DECAY_THUNDER : Const.FIRE_DECAY_RAIN);
        }

        // 潮湿气体的冷却强度按入水速率折算
        private double cooling(double air, double immersion, double snowfall, double rainfall) {
            // 维度湿度达到满值后不再增强冷却
            double gas = immersion * Const.DIMENSION_GAS_FACTOR * Math.min(1.0, effectiveDimensionWet());

            // 同帧的冷却来源只取最大值
            return Math.max(Math.max(air, gas), Math.max(water ? immersion : 0.0,
                Math.max(snow ? snowfall : 0.0, rain ? rainfall : 0.0)));
        }

        // 出水残留至少按自然蒸发速度推进
        double waterDryRate() {
            // 取自然蒸发与热源烘干中较快的速率
            return Math.max(1.0, heating(Const.WATER_DRY_LAVA, Const.WATER_DRY_FIRE, Const.WATER_DRY_ON_FIRE));
        }

        // 雨雪残留共用热源烘干速率
        double wetHeatDecay() {
            return heating(Const.WET_DECAY_LAVA, Const.WET_DECAY_FIRE, Const.WET_DECAY_ON_FIRE);
        }

        // 干燥气体按火焰效力折算，与直接接触和着火择强
        private double heating(double molten, double flame, double burning) {
            // 各热源只取最强值，避免重复烘干
            return Math.max(flame * Const.DIMENSION_GAS_FACTOR * effectiveDimensionDry(),
                Math.max(lava ? molten : 0.0, Math.max(fire ? flame : 0.0, onFire ? burning : 0.0)));
        }
    }

    private double waterAge = Const.INITIAL_WATER_AGE;
    private double rainBonus;
    private double snowBonus;
    private double lavaProtection;
    private double fireProtection;
    private double interval;
    private double activity = Const.MOVING_ACTIVITY;
    private double rainDecay = Const.RAIN_DECAY;
    private double scopedWet;
    private double scopedDry;
    public double automaticWet;
    public double automaticDry;
    public double wet;
    public double dry;
    private Environment environment = Environment.resolve(null, false, false, false, false, false, false, false, false, 0.0, 0.0);
    public final Manual wetCommand = new Manual();
    public final Manual dryCommand = new Manual();

    // 推进气候状态机一步，更新淋雨、踩雪、离水残留与较强热源防护值
    public void tick(
        double seconds,
        boolean water,
        boolean lava,
        boolean fire,
        boolean onFire,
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
        double needed;
        double heatDecay;
        Environment next;

        if (!Double.isFinite(seconds) || seconds <= 0.0 || !Double.isFinite(rain)
                || !(dimensionWet >= 0.0 && dimensionWet <= Const.MAX_WET)
                || !(dimensionDry >= 0.0 && dimensionDry <= 1.0) || !(snow >= 0.0 && snow <= 1.0)) return;
        activity = moving ? Const.MOVING_ACTIVITY : Const.STATIONARY_ACTIVITY;
        next = Environment.resolve(environment, water, lava, fire, onFire, dirtyWater, rain > 0.0, rain >= 1.0,
            snow > 0.0, dimensionWet, dimensionDry);
        rainDecay = settings.rainWetDecay;
        wetCommand.tick(seconds);
        dryCommand.tick(seconds);
        // 离水首帧保留起点，直接踏入热源时立即蒸发
        waterAge = next.water() || (environment.water() && !next.heat()) ? 0.0
            : Math.min(Double.MAX_VALUE, waterAge + seconds * activity * next.waterDryRate());
        // 仅将略低于终点的离水时长归拢到终点
        if (waterAge >= Const.WATER_DECAY_BOUNDARY && waterAge < Const.WATER_DECAY_SECONDS) {
            waterAge = Const.WATER_DECAY_SECONDS;
        }
        environment = next;
        // 仅有效雪面提供潮湿下限
        if (next.snow()) snowBonus = Math.max(snowBonus, snow);
        // 直接取余保留共享时钟相位，避免极大时长逐步相减失去精度
        steps = Math.floor(seconds / Const.TICK_INTERVAL);
        // 累加不足整步的时钟余量
        interval += seconds % Const.TICK_INTERVAL;
        if (interval + Const.TIME_EPSILON >= Const.TICK_INTERVAL) {
            // 仅对小数余量进位，避免超大步长吞掉旧相位
            interval = Math.max(0.0, interval - Const.TICK_INTERVAL);
            steps++;
        }
        if (steps > 0.0) {
            // 同一环境内各分量单调接近目标，合并所有有效步长后只需钳制一次
            change = Math.min(Double.MAX_VALUE, steps) * activity;
            heatDecay = next.wetHeatDecay();
            cap = next.thunder() ? settings.thunderWetCap : next.rain() ? settings.rainWetCap : 0.0;
            // 雷暴转小雨时从上方向普通雨量上限回落
            rainBonus = rainBonus > cap
                ? decayToward(rainBonus, cap, Math.max(rainDecay, heatDecay) * change)
                : Math.min(cap, rainBonus + (next.thunder() ? settings.thunderWetGain : settings.rainWetGain) * change);
            // 离雪或进入低湿雪层时保留渐退过程
            snowBonus = decayToward(snowBonus, next.snow() ? snow : 0.0, Math.max(Const.SNOW_DECAY, heatDecay) * change);
            if (next.lava()) {
                // 接触岩浆时累积防护并限制上限
                lavaProtection = Math.min(1.0, lavaProtection + Const.LAVA_GAIN * change);
            } else if (!next.onFire()) {
                // 灭火后按当前介质冷却岩浆余热
                lavaProtection = decayToward(lavaProtection, 0.0, next.lavaDecayRate() * change);
            }
            if (next.fire()) {
                // 火焰独立积累热量
                fireProtection = Math.min(1.0, fireProtection + Const.FIRE_GAIN * change);
            } else if (!next.onFire()) {
                // 灭火后按当前介质冷却火焰余热
                fireProtection = decayToward(fireProtection, 0.0, next.fireDecayRate() * change);
            }
        }
        if (next.onFire() && next.effectiveDimensionDry() < Const.ON_FIRE_MIN_DRY) {
            // 反推维度加成之外达到着火保底所需的防护
            needed = (Const.ON_FIRE_MIN_DRY - next.effectiveDimensionDry()) / (1.0 - next.effectiveDimensionDry());
            // 沿用较强热源的衰减速度，同强度归入火焰
            if (Math.max(lavaProtection, fireProtection) < needed) {
                if (lavaProtection > fireProtection) lavaProtection = needed;
                else fireProtection = needed;
            }
        }
        // 取浑水、踩雪、降雨、出水残留与维度湿度的最大值作为自动潮湿值
        automaticWet = Math.max(
            Math.max(next.dirtyWater() ? Const.DIRTY_WATER_WET : 0.0, snowBonus),
            Math.max(next.effectiveDimensionWet(), Math.max(rainBonus, decay(waterAge, Const.WATER_INITIAL_WET)))
        );
        // 维度干燥度与较强热源防护合成最终自动干燥度
        automaticDry = 1.0 - (1.0 - next.effectiveDimensionDry()) * (1.0 - Math.max(lavaProtection, fireProtection));
        refresh();
    }

    // 衰减接近目标时消除浮点尾差，避免残留触发潮湿或干燥判定
    private static double decayToward(double value, double target, double amount) {
        double next;
        double tolerance;

        // 没有衰减时保留微量强度并保证环境下限
        if (amount <= 0.0 || value <= target) return Math.max(target, value);
        // 扣除本次结算的总衰减量
        next = value - amount;
        // 按剩余跨度与本次衰减量的较大值缩放容差，吸收连续衰减的累计误差
        tolerance = Math.max(Math.abs(value - target), amount) * Const.DECAY_EPSILON;
        // 到达或越过容差边界时精确归拢至目标值
        return next <= target + tolerance ? target : next;
    }

    // 设置不落盘的临时区域气候加成，非法或过小值归零并钳制到有效范围
    public void setScoped(double wetBonus, double dryBonus) {
        scopedWet = Double.isFinite(wetBonus) && wetBonus > Const.SCOPED_EPSILON ? Math.min(Const.MAX_WET, wetBonus) : 0.0;
        scopedDry = Double.isFinite(dryBonus) && dryBonus > Const.SCOPED_EPSILON ? Math.min(1.0, dryBonus) : 0.0;
    }

    // 获取当前临时区域潮湿强度
    public double scopedWet() {
        return scopedWet;
    }

    // 获取当前临时区域干燥强度
    public double scopedDry() {
        return scopedDry;
    }

    // 获取纳入临时气候后的当前有效潮湿强度
    public double effectiveWet() {
        return Math.max(wet, scopedWet);
    }

    // 获取纳入临时气候后的当前有效干燥强度
    public double effectiveDry() {
        return Math.max(dry, scopedDry);
    }

    // 获取纳入临时气候后的有效潮湿展示等级
    public int effectiveWetLevel() {
        // 自动与已规范化的临时湿度取较强值
        return Math.max(wetCommand.level, activeLevel(Math.max(automaticWet, scopedWet)));
    }

    // 获取纳入临时气候后的有效干燥展示等级
    public int effectiveDryLevel() {
        // 自动与已规范化的临时干燥取较强值
        return Math.max(dryCommand.level, activeLevel(Math.max(automaticDry, scopedDry)));
    }

    // 计算普通地面行走时的综合潮湿/干燥沾灰倍率
    public double ordinaryMultiplier(double ground) {
        double activeWet = effectiveWet();

        // 潮湿时按非线性增强地面沾灰系数，再乘以干燥减免因子
        return (activeWet > 0.0 ? 1.0 + activeWet * ground * (1.0 + activeWet) : ground) * (1.0 - effectiveDry());
    }

    // 计算浑水浸染倍率（仅受手动与临时潮湿以及有效干燥影响，不受自然雨雪驱动）
    public double stainMultiplier() {
        // 手动与临时湿度强化沉积，有效干燥按比例抵消
        return (1.0 + Math.max(wetCommand.level * Const.TICK_INTERVAL, scopedWet)) * (1.0 - effectiveDry());
    }

    // 判断当前是否处于湿润状态（湿润环境下跳跃不抖落干浮尘）
    public boolean moist(boolean water, double rain) {
        return water || rain > 0.0 || effectiveWet() > 0.0;
    }

    // 将经过临时气候阈值过滤的强度换算为展示等级
    public static int level(double change) {
        return change > Const.SCOPED_EPSILON ? activeLevel(change) : 0;
    }

    // 为已生效的自然气候保留最低展示等级
    private static int activeLevel(double change) {
        if (!Double.isFinite(change) || change <= 0.0) return 0;
        // 按每档步长向上取整并抵消等级边界的浮点误差
        return Math.min(Const.MAX_LEVEL, Math.max(1, (int) Math.ceil(change / Const.TICK_INTERVAL - 1e-9)));
    }

    // 计算离开水体后的三段式连续线性衰减曲线
    public static double decay(double age, double initial) {
        if (initial <= 0.0 || age >= Const.WATER_DECAY_BOUNDARY) return 0.0;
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
        double scoped = wetEffect ? scopedWet : scopedDry;
        double permanentStrength;
        double waterRemaining;
        double heatDecay = environment.wetHeatDecay();
        // 热源可烘干配置为自然常驻的雨水
        double rainRate = Math.max(rainDecay, heatDecay);
        boolean sustainedHeat = environment.heat() || environment.onFire();
        Manual manual = wetEffect ? wetCommand : dryCommand;

        // 临时气候实际达到当前最强来源时才显示为持续生效
        if (scoped > 0.0 && scoped >= Math.max(system, manual.level * Const.TICK_INTERVAL)) return Const.PERMANENT;

        // 避雨后仅在自然衰减和热源烘干均无效时将雨水计入常驻来源
        permanentStrength = wetEffect
            ? Math.max(environment.effectiveDimensionWet(), Math.max(environment.water() ? Const.WATER_INITIAL_WET : 0.0,
                Math.max(environment.rain() || rainRate <= 0.0 ? rainBonus : 0.0,
                    environment.snow() ? snowBonus : 0.0)))
            : sustainedHeat ? automaticDry : environment.effectiveDimensionDry();
        // 永久环境源优先于同强度或更弱的有限手动效果
        if (permanentStrength > 0.0 && permanentStrength >= system - 1e-8
                && manual.level * Const.TICK_INTERVAL <= permanentStrength + 1e-8) return Const.PERMANENT;
        // 环境源离开后，同强度手动效果继续显示自己的剩余时长
        if (manual.level > 0 && manual.level * Const.TICK_INTERVAL >= system - 1e-8) return manual.remaining;
        if (wetEffect) {
            if (permanentStrength > 0.0 || environment.rain() || environment.snow()) return Const.PERMANENT;
            // 快照中的离水时长也按相同边界归零
            waterRemaining = waterAge >= Const.WATER_DECAY_BOUNDARY ? 0.0 : Const.WATER_DECAY_SECONDS - waterAge;
            // 取离水残留、降雨与积雪三者中最后消散的时长
            return Math.max(waterRemaining / environment.waterDryRate(),
                Math.max(recoveryTime(rainBonus, rainRate), recoveryTime(snowBonus, Math.max(Const.SNOW_DECAY, heatDecay))));
        }
        if (sustainedHeat) return Const.PERMANENT;
        // 取两种余热中较晚消散的时长
        return Math.max(recoveryTime(lavaProtection, environment.lavaDecayRate()),
            recoveryTime(fireProtection, environment.fireDecayRate()));
    }

    // 结合当前共享时钟相位估算某项衰减值归零所需秒数
    private double recoveryTime(double value, double step) {
        double steps;

        if (value <= 0.0) return 0.0;
        // 非正步长无法消散已有强度，避免除零
        if (step <= 0.0) return Const.PERMANENT;
        // 按整步向上取整并抵消步数边界的舍入误差
        steps = Math.ceil(value / step - Const.TIME_EPSILON);
        // 步数溢出时先折算秒数，仅在时长也溢出时取最大有限值
        if (!Double.isFinite(steps)) return Math.min(Double.MAX_VALUE, value * Const.TICK_INTERVAL / step);
        // 扣除当前时钟周期已经走过的时间
        return Math.max(0.0, steps * Const.TICK_INTERVAL - interval);
    }

    // 取环境自动值与手动指令值的较大者，刷新当前生效的潮湿/干燥系数
    public void refresh() {
        // 将手动等级折算为系数并与环境自动值取较大值
        wet = Math.max(automaticWet, wetCommand.level * Const.TICK_INTERVAL);
        // 手动干燥折算后限制在防护上限内
        dry = Math.max(automaticDry, Math.min(1.0, dryCommand.level * Const.TICK_INTERVAL));
    }

    // 手动隐藏覆盖全部环境与临时水花
    public int wetParticleLevel() {
        if (wetCommand.level > 0 && wetCommand.hideParticles) return 0;
        // 取较强的有效潮湿等级并限制粒子负载
        return Math.min(WetParticleModel.Const.MAX_LEVEL, effectiveWetLevel());
    }

    // 冷热源或衰减速率切换时立即刷新倒计时
    public boolean sourceChanged(Snapshot previous) {
        return previous == null || environment.lava() != previous.wasLava() || environment.fire() != previous.wasFire()
            || environment.onFire() != previous.wasOnFire() || environment.water() != previous.wasWater()
            || environment.rain() != previous.wasRain() || environment.thunder() != previous.wasThunder()
            || environment.snow() != previous.wasSnow() || environment.dimensionWet() != previous.dimensionWetValue()
            || environment.dimensionDry() != previous.dimensionDryValue() || rainDecay != previous.rainDecay();
    }

    // 被其他效果遮盖的余热仍需按同步间隔更新
    public boolean heatChanged(Snapshot previous) {
        return previous == null || fireProtection != previous.fireProtection() || lavaProtection != previous.lavaProtection();
    }

    // 导出当前全部气候字段为不可变快照
    public Snapshot snapshot() {
        return new Snapshot(
            waterAge, rainBonus, snowBonus, lavaProtection, interval, activity,
            environment.water(), environment.lava(), environment.rain(), environment.snow(), automaticWet, automaticDry, wet, dry,
            wetCommand.level, wetCommand.remaining, dryCommand.level, dryCommand.remaining,
            environment.dimensionWet(), environment.dimensionDry(), wetCommand.hideParticles, dryCommand.hideParticles, rainDecay,
            fireProtection, environment.fire(), environment.onFire(), environment.thunder()
        );
    }

    // 从快照完整恢复所有内部计时器与状态标志
    public void restore(Snapshot s) {
        if (s == null || !s.valid()) s = new Climate().snapshot();
        // 浑水保底已计入自动湿度，不参与残留计时
        environment = Environment.resolve(environment, s.wasWater(), s.wasLava(), s.wasFire(), s.wasOnFire(), false,
            s.wasRain(), s.wasThunder(), s.wasSnow(), s.dimensionWetValue(), s.dimensionDryValue());
        waterAge = s.waterAge();
        rainBonus = s.rainBonus();
        rainDecay = s.rainDecay();
        snowBonus = s.snowBonus();
        lavaProtection = s.lavaProtection();
        interval = s.interval();
        activity = s.activity();
        fireProtection = s.fireProtection();
        automaticWet = s.automaticWet();
        automaticDry = s.automaticDry();
        wet = s.wet();
        dry = s.dry();
        wetCommand.set(s.wetManualLevel(), s.wetManualRemaining(), s.wetManualHideParticles());
        dryCommand.set(s.dryManualLevel(), s.dryManualRemaining(), s.dryManualHideParticles());
        // 快照不包含临时区域气候，恢复或清空时一并归零
        scopedWet = 0.0;
        scopedDry = 0.0;
    }

    // 重置气候状态为初始清爽状态
    public void clear() {
        restore(new Climate().snapshot());
    }
}
