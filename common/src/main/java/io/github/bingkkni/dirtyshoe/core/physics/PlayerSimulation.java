package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import java.util.List;

// 双端共用的单玩家脏污物理步进器，统一驱动位移沾灰、跳跃抖落、气候与多介质清洗浸染
public final class PlayerSimulation {
    // 步进时长、位移阈值、维度系数与介质清洗浸染参数常量
    public static final class Const {
        public static final double TICK_SECONDS = 0.05; // 单个游戏 tick 对应的模拟秒数
        public static final double MOVE_EPSILON = 0.0001; // 判定移动状态的最小位移阈值
        public static final double TELEPORT_DIST_SQ = 16.0; // 单 tick 位移平方超过此阈值即视为传送
        public static final double END_DIMENSION_FACTOR = 0.6; // 末地维度环境湿度倍率
        public static final double NETHER_DIMENSION_FACTOR = 0.35; // 下界维度环境湿度倍率
        public static final double SPRINT_FACTOR = 1.05; // 疾跑时的额外扬尘倍率
        public static final double CLEAN_WATER_WALK_FACTOR = 0.5; // 清水浅涉时地面沾灰折减倍率
        public static final double DRY_JUMP_FACTOR = 0.95; // 干燥跳跃落地时的沾灰折减倍率
        public static final double LAVA_WASH = 0.30; // 岩浆清洗比例
        public static final double FIRE_WASH = 0.1; // 火焰清洗比例
        public static final double WATER_WASH = 0.05; // 涉水与装水炼药锅清洗比例
        public static final double SWIM_WASH = 0.01; // 游泳清洗比例
        public static final double SNOW_WASH = 0.02; // 积雪清洗比例
        public static final double POWDER_WASH = 0.05; // 细雪清洗比例
        public static final double SNOW_WETNESS = 0.5; // 踩踏积雪提供的潮湿基础值
        public static final double POWDER_SNOW_WETNESS = 0.3; // 陷入细雪提供的潮湿基础值
        public static final double STAIN_UNIT = 0.5; // 浑水浸染的时间与距离换算基准
        public static final double IDLE_STAIN = 0.008; // 静止浸泡时的沉积速率
        public static final double SWIM_STAIN = 0.006; // 游泳时的沉积速率
        public static final double WALK_STAIN = 0.004; // 涉水行走时的沉积速率
        public static final double IDLE_CAP = 0.5; // 静止浸泡扩散覆盖上限
        public static final double MOVING_CAP = 0.8; // 主动移动扩散覆盖上限
        private static final RainSettings DEFAULT_RAIN = new RainSettings(); // 空降雨配置时复用的只读默认参数

        private Const() {}
    }

    // 清洗策略回调可识别的接触介质编号
    public static final class WashMedium {
        public static final int WATER_WALK = 1; // 清水浅涉行走
        public static final int WATER_SWIM = 2; // 清水游泳
        public static final int CAULDRON = 3; // 装水炼药锅
        public static final int LAVA = 4; // 岩浆
        public static final int FIRE = 5; // 火焰与营火
        public static final int SNOW = 6; // 积雪
        public static final int POWDER_SNOW = 7; // 细雪

        private WashMedium() {}
    }

    // 外部运行时按介质动态缩放、取消清洗或中止当前接触模拟的策略回调
    @FunctionalInterface
    public interface WashPolicy {
        // 默认放行原倍率与会话失效中止信号常量
        final class Const {
            public static final double ABORT = Double.NaN; // 会话失效时中止本帧剩余接触与浑水模拟的信号值
            public static final WashPolicy DEFAULT = (medium, baseFraction) -> 1.0; // 不修改基础清洗比例的默认策略

            private Const() {}
        }

        // 返回当前接触介质的清洗倍率，非正数表示取消清洗，NaN 表示会话失效并中止本帧剩余接触模拟
        double multiplier(int medium, double baseFraction);
    }

    // 单步模拟可附加的非持久化运行时修饰器
    public record RuntimeModifiers(
        double walkDirt,
        double dirtyWaterStain,
        double scopedWet,
        double scopedDry,
        WashPolicy washPolicy
    ) {
        // 修饰器上限与空实现常量
        public static final class Const {
            public static final double MAX_DIRT_MULTIPLIER = 100.0; // 外部修饰器允许的行走沾灰倍率上限
            public static final RuntimeModifiers NONE = new RuntimeModifiers(
                1.0, 1.0, 0.0, 0.0, WashPolicy.Const.DEFAULT
            ); // 无额外修饰器的默认空配置

            private Const() {}
        }

        // 严格钳制倍率与临时气候范围并补齐空策略
        public RuntimeModifiers {
            walkDirt = Double.isFinite(walkDirt) ? Math.max(0.0, Math.min(Const.MAX_DIRT_MULTIPLIER, walkDirt)) : 1.0;
            dirtyWaterStain = Double.isFinite(dirtyWaterStain)
                ? Math.max(0.0, Math.min(DirtyShoeConfig.Const.MAX_WASH_STAIN, dirtyWaterStain)) : 1.0;
            scopedWet = Double.isFinite(scopedWet) ? Math.max(0.0, Math.min(Climate.Const.MAX_WET, scopedWet)) : 0.0;
            scopedDry = Double.isFinite(scopedDry) ? Math.max(0.0, Math.min(1.0, scopedDry)) : 0.0;
            washPolicy = washPolicy == null ? WashPolicy.Const.DEFAULT : washPolicy;
        }
    }

    // 单个 tick 推进所需的完整环境与运动状态快照
    public record StepInput(
        double x,
        double y,
        double z,
        boolean onGround,
        boolean jumping,
        boolean sprinting,
        boolean swimming,
        boolean spectator,
        boolean canMove,
        boolean leftOuter,
        boolean rightOuter,
        double groundFactor,
        double rain,
        double dimensionWet,
        double dimensionDry,
        RainSettings rainSettings,
        ActionSettings actions,
        double dirtRateMultiplier,
        MediumContact contact,
        boolean onFire,
        RuntimeModifiers modifiers
    ) {}

    private long seedCounter;
    private double prevX;
    private double prevY;
    private double prevZ;
    private double jumpWalkDistance;
    private double jumpSprintDistance;
    public double ground = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    private double fireFraction;
    private double lavaFraction;
    private double waterFraction;
    private double cauldronFraction;
    private double snowFraction;
    private double powderFraction;
    private boolean hasPrevious;
    private boolean wasOnGround = true;
    private boolean jumping;
    private boolean jumpDry;
    public boolean inWater;
    public boolean inLava;
    public boolean inFire;
    private boolean washArmorCheck;
    public final SoilState soil;
    public final Climate climate;
    private final boolean[] clean = new boolean[LegPixel.Const.COUNT];
    private final boolean[] cauldron = new boolean[LegPixel.Const.COUNT];
    private SoilState.WashSession waterWalkSession;
    private SoilState.WashSession waterSwimSession;
    private SoilState.WashSession cauldronSession;
    private SoilState.WashSession lavaSession;
    private SoilState.WashSession fireSession;
    private SoilState.WashSession snowSession;
    private SoilState.WashSession powderSession;
    private SoilLayer washBoots;
    private SoilLayer washLeggings;
    private List<SoilLayer> washLayers;
    public MediumContact contact = MediumContact.Const.EMPTY;

    // 绑定玩家脏污状态、气候实例与初始随机种子
    public PlayerSimulation(SoilState soil, Climate climate, long seed) {
        this.soil = soil;
        this.climate = climate;
        this.seedCounter = seed;
    }

    // 根据维度注册名映射对应的基础环境湿度倍率
    public static double dimensionFactor(String dimensionId) {
        if ("minecraft:the_end".equals(dimensionId)) return Const.END_DIMENSION_FACTOR;
        if ("minecraft:the_nether".equals(dimensionId)) return Const.NETHER_DIMENSION_FACTOR;
        return 1.0;
    }

    // 切换护甲沾灰开关并在发生变化时重置清洗会话
    public void setArmorCheck(boolean enabled) {
        if (soil.armorCheck == enabled) return;
        soil.armorCheck = enabled;
        resetWashSessions();
    }

    // 本地配置接管护甲开关时清除旧存档的覆盖状态
    public void applyLocalArmorCheck(boolean enabled) {
        soil.armorOverride = SoilState.ArmorOverride.FOLLOW;
        setArmorCheck(enabled);
    }

    // 发生传送、重生或切维度时清除位移参考点、跳跃状态与全部清洗会话
    public void teleport() {
        hasPrevious = false;
        wasOnGround = true;
        resetJump();
        resetWashSessions();
    }

    // 重置全部介质清洗会话的基准与未结算步距
    public void resetWashSessions() {
        waterWalkSession = null;
        waterSwimSession = null;
        cauldronSession = null;
        lavaSession = null;
        fireSession = null;
        snowSession = null;
        powderSession = null;
        washLayers = null;
        washBoots = null;
        washLeggings = null;
    }

    // 玩家死亡时清空皮肤脏污与气候并重置运动学状态
    public void clearForDeath() {
        soil.clearSkinOnly();
        climate.clear();
        teleport();
        ground = 1.0;
        currentMultiplier = 1.0;
        inWater = false;
        inLava = false;
        inFire = false;
        contact = MediumContact.Const.EMPTY;
    }

    // 终止跳跃并丢弃两种步态的未结算距离
    private void resetJump() {
        jumping = jumpDry = false;
        jumpWalkDistance = jumpSprintDistance = 0.0;
    }

    // 记录起跳起点并判定本段跳跃是否处于干燥环境
    public void jump() {
        resetJump();
        jumping = true;
        jumpDry = !climate.moist(inWater, rain) && !inLava;
    }

    // 采样前只读判断本帧是否真实移动，首次定位、非有限坐标及传送不扩大飞溅带
    public boolean isMovingTo(double x, double y, double z) {
        double squared = displacementSquared(x, y, z);

        // 在平方距离上比较步进使用的移动与传送阈值
        return squared > Const.MOVE_EPSILON * Const.MOVE_EPSILON && squared <= Const.TELEPORT_DIST_SQ;
    }

    // 计算相对上一次有效步进位置的三维位移平方
    private double displacementSquared(double x, double y, double z) {
        double dx;
        double dy;
        double dz;

        if (!hasPrevious) return 0.0;
        // 保留垂直分量，使原地跳跃也能触发移动判定
        dx = x - prevX;
        // 计算垂直位移以纳入清洗步距
        dy = y - prevY;
        // 计算另一水平轴上的位移
        dz = z - prevZ;
        // 用位移平方比较移动阈值
        return dx * dx + dy * dy + dz * dz;
    }

    // 推进一个游戏 tick 的完整沾灰、跳跃抖落、气候更新与多介质清洗浸染
    public void step(StepInput input) {
        double squared;
        double horizontal = 0.0;
        double distance = 0.0;
        double snowWet;
        double dirtRate;
        double base;
        double walkMultiplier;
        double sprintMultiplier;
        double jumpFactor;
        double weather;
        boolean moving;
        MediumContact current;
        RainSettings settings;
        ActionSettings actions = input.actions();
        RuntimeModifiers mods = input.modifiers() == null ? RuntimeModifiers.Const.NONE : input.modifiers();

        current = input.contact() == null ? MediumContact.Const.EMPTY : input.contact();
        // 所有外部清洗策略均确认有效后才允许写入位移、气候与共享污渍图层
        if (!prepareWash(current, input.spectator(), input.swimming(), actions, mods.washPolicy())) return;
        soil.leftOuter = input.leftOuter();
        soil.rightOuter = input.rightOuter();
        if (Double.isFinite(input.x()) && Double.isFinite(input.y()) && Double.isFinite(input.z())) {
            squared = displacementSquared(input.x(), input.y(), input.z());
            if (squared > Const.TELEPORT_DIST_SQ) {
                // 超阈值瞬移丢弃本步位移并重置清洗会话
                resetWashSessions();
                resetJump();
            } else if (hasPrevious) {
                // 水平步距驱动行走沾灰，三维步距用于游泳、锅内与积雪清洗
                horizontal = Math.hypot(input.x() - prevX, input.z() - prevZ);
                // 将三维位移平方还原为清洗步距
                distance = Math.sqrt(squared);
            }
            prevX = input.x();
            prevY = input.y();
            prevZ = input.z();
            hasPrevious = true;
        }
        moving = distance > Const.MOVE_EPSILON;
        contact = current;
        inWater = current.hasWater;
        inLava = current.hasLava;
        inFire = current.hasFire;
        rain = Double.isFinite(input.rain()) ? input.rain() : 0.0;
        settings = input.rainSettings() == null ? Const.DEFAULT_RAIN : input.rainSettings();
        // 限制地表沾灰倍率至动态规则允许上限
        ground = Double.isFinite(input.groundFactor())
            ? Math.max(0.0, Math.min(RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER, input.groundFactor())) : 1.0;
        // 限制全局沾灰倍率的有效范围
        dirtRate = Double.isFinite(input.dirtRateMultiplier()) ? SurfaceRules.clampFactor(input.dirtRateMultiplier()) : 1.0;
        // 综合踩雪与细雪基础潮湿度推进气候状态机
        snowWet = Math.max(
            current.hasSnow ? Const.SNOW_WETNESS : 0.0,
            current.hasPowderSnow ? Const.POWDER_SNOW_WETNESS : 0.0
        );
        climate.tick(Const.TICK_SECONDS, inWater, inLava, inFire, input.onFire(), current.hasDirty, rain,
            input.dimensionWet(), input.dimensionDry(), moving, snowWet, settings);
        // 在计算倍率与湿润判定前应用本步临时区域气候
        climate.setScoped(mods.scopedWet(), mods.scopedDry());
        // 两种步态共享环境倍率，疾跑加成只作用于对应位移
        base = climate.ordinaryMultiplier(ground)
            // 仅在清水中叠加涉水沾灰折减
            * (inWater && !current.hasDirty ? Const.CLEAN_WATER_WALK_FACTOR * actions.cleanWaterWalkDirt : 1.0);
        // 根据降雨强度选取天气倍率
        weather = rain <= 0.0 ? 1.0 : rain >= 1.0 ? settings.thunderDirtMultiplier : settings.rainDirtMultiplier;
        // 保持地面与落地结算的倍率运算顺序一致，外部修饰器不受地表倍率上限截断
        walkMultiplier = base * dirtRate * weather * mods.walkDirt();
        // 仅疾跑段叠加疾跑基础加成与动作倍率
        sprintMultiplier = base * (Const.SPRINT_FACTOR * actions.sprintDirt) * dirtRate * weather * mods.walkDirt();
        // 按当前步态选取地面沾灰倍率
        currentMultiplier = input.sprinting() ? sprintMultiplier : walkMultiplier;
        // 服务端无客户端跳跃回调时通过离地边沿检测自动开启跳跃结算
        if (input.canMove() && !jumping && input.jumping() && wasOnGround && !input.onGround()) {
            jump();
        }
        wasOnGround = input.onGround();
        if (!input.canMove()) {
            resetJump();
        } else if (jumping) {
            if (input.sprinting()) {
                // 疾跑距离只计入当前帧的水平位移
                jumpSprintDistance += horizontal;
            } else {
                // 落地时切换步态不影响此前累计的距离
                jumpWalkDistance += horizontal;
            }
            // 任一帧沾湿都会取消整段跳跃的干燥加成
            jumpDry &= !climate.moist(inWater, rain) && !inLava;
            if (input.onGround()) {
                // 分段叠加干燥倍率，整次跳跃只抖落一次
                jumpFactor = jumpDry ? Const.DRY_JUMP_FACTOR * actions.dryJumpDirt : 1.0;
                // 按步行倍率结算非疾跑段
                if (jumpWalkDistance > 0.0) soil.walk(jumpWalkDistance, walkMultiplier * jumpFactor);
                // 只给疾跑段叠加疾跑加成
                if (jumpSprintDistance > 0.0) soil.walk(jumpSprintDistance, sprintMultiplier * jumpFactor);
                // 干跳抖落按整次跳跃结算，避免两种步态重复扣减
                if (jumpDry && actions.dryJumpShake > 0.0) soil.shake(actions.dryJumpShake);
                resetJump();
            } else if (inWater) {
                // 只有悬空入水才取消跳跃，浅水触地仍需结算
                resetJump();
            }
        } else if (input.onGround() && !input.swimming()) {
            // 地面移动按当前步态直接累计沾灰预算
            soil.walk(horizontal, currentMultiplier);
        }
        applyContacts(current, input.spectator(), input.swimming(), input.canMove(), horizontal, distance, dirtRate,
            actions, mods.dirtyWaterStain());
    }

    // 独立结算流体、炼药锅与积雪接触的清洗和浑水沉积逻辑
    public void tickContacts(
        MediumContact current,
        boolean spectator,
        boolean swimming,
        boolean canMove,
        double horizontal,
        double distance,
        double dirtRateMultiplier,
        ActionSettings actions,
        double dirtyWaterStainMultiplier,
        WashPolicy washPolicy
    ) {
        if (!prepareWash(current, spectator, swimming, actions, washPolicy)) return;
        applyContacts(
            current, spectator, swimming, canMove,
            horizontal, distance, dirtRateMultiplier, actions, dirtyWaterStainMultiplier
        );
    }

    // 预先计算清水/炼药锅掩码并询问全部激活介质的清洗策略，任一回调中止返回 false
    private boolean prepareWash(
        MediumContact current,
        boolean spectator,
        boolean swimming,
        ActionSettings actions,
        WashPolicy washPolicy
    ) {
        double waterBase;
        boolean anyClean = false;
        boolean anyCauldron = false;
        boolean clearWater;
        WashPolicy policy = washPolicy == null ? WashPolicy.Const.DEFAULT : washPolicy;

        if (spectator || current == null || current == MediumContact.Const.EMPTY || current.isEmpty()) return true;
        // 将清水动作分开计量，关闭时跳过对应的像素扫描
        waterBase = swimming ? Const.SWIM_WASH * actions.waterSwimWash : Const.WATER_WASH * actions.waterWalkWash;
        if (current.hasWater && !current.hasLava && (waterBase > 0.0 || actions.cauldronWash > 0.0)) {
            // 浑水仅参与浸染，不能同时清洗同一接触像素
            for (int i = 0; i < clean.length; i++) {
                clearWater = current.water[i] && !current.dirty[i];
                clean[i] = clearWater && !current.cauldron[i];
                cauldron[i] = clearWater && current.cauldron[i];
                anyClean |= clean[i];
                anyCauldron |= cauldron[i];
            }
        }
        // 按火焰接触与动作倍率询问清洗策略
        fireFraction = effectiveWash(policy, WashMedium.FIRE, current.hasFire, Const.FIRE_WASH * actions.fireWash);
        if (Double.isNaN(fireFraction)) return false;
        // 按岩浆接触与动作倍率询问清洗策略
        lavaFraction = effectiveWash(policy, WashMedium.LAVA, current.hasLava, Const.LAVA_WASH * actions.lavaWash);
        if (Double.isNaN(lavaFraction)) return false;
        // 仅在实际接触清水时询问策略，取消时由零比例释放会话步距
        waterFraction = effectiveWash(policy, swimming ? WashMedium.WATER_SWIM : WashMedium.WATER_WALK, anyClean, waterBase);
        if (Double.isNaN(waterFraction)) return false;
        // 仅在实际接触锅水时询问策略
        cauldronFraction = effectiveWash(policy, WashMedium.CAULDRON, anyCauldron, Const.WATER_WASH * actions.cauldronWash);
        if (Double.isNaN(cauldronFraction)) return false;
        // 按积雪动作倍率询问清洗策略
        snowFraction = effectiveWash(policy, WashMedium.SNOW, current.hasSnow, Const.SNOW_WASH * actions.snowWash);
        if (Double.isNaN(snowFraction)) return false;
        // 按细雪动作倍率询问清洗策略
        powderFraction = effectiveWash(policy, WashMedium.POWDER_SNOW, current.hasPowderSnow, Const.POWDER_WASH * actions.powderSnowWash);
        return !Double.isNaN(powderFraction);
    }

    // 在外部清洗策略全部确认有效后，按既有顺序写入各介质清洗会话与浑水浸染
    private void applyContacts(
        MediumContact current,
        boolean spectator,
        boolean swimming,
        boolean canMove,
        double horizontal,
        double distance,
        double dirtRateMultiplier,
        ActionSettings actions,
        double dirtyWaterStainMultiplier
    ) {
        double walked;
        double dirtRate;
        double stainFactor;
        double modifier;
        double scale;
        List<SoilLayer> layers;

        if (spectator || current == null || current == MediumContact.Const.EMPTY || current.isEmpty()) {
            resetWashSessions();
            return;
        }
        walked = swimming ? distance : horizontal;
        // 仅在装备绑定或护甲开关变化时重建清洗图层列表，保持稳态零分配
        if (washLayers == null
                || washBoots != soil.boots
                || washLeggings != soil.leggings
                || washArmorCheck != soil.armorCheck) {
            washBoots = soil.boots;
            washLeggings = soil.leggings;
            washArmorCheck = soil.armorCheck;
            washLayers = soil.layers();
        }
        layers = washLayers;
        // 按已确认策略依次结算各介质清洗与姿态切换
        fireSession = wash(fireSession, layers, current.hasFire, current.fire, distance, fireFraction);
        lavaSession = wash(lavaSession, layers, current.hasLava, current.lava, distance, lavaFraction);
        waterWalkSession = wash(waterWalkSession, layers, waterFraction > 0.0 && !swimming, clean, horizontal, waterFraction);
        waterSwimSession = wash(waterSwimSession, layers, waterFraction > 0.0 && swimming, clean, distance, waterFraction);
        cauldronSession = wash(cauldronSession, layers, cauldronFraction > 0.0, cauldron, distance, cauldronFraction);
        snowSession = wash(snowSession, layers, current.hasSnow, current.snow, distance, snowFraction);
        powderSession = wash(powderSession, layers, current.hasPowderSnow, current.powderSnow, distance, powderFraction);
        if (!current.hasDirty) return;
        // 将浑水沉积使用的全局倍率与外部修饰倍率限制在有效范围
        dirtRate = Double.isFinite(dirtRateMultiplier) ? SurfaceRules.clampFactor(dirtRateMultiplier) : 1.0;
        stainFactor = Double.isFinite(dirtyWaterStainMultiplier)
            ? Math.max(0.0, Math.min(DirtyShoeConfig.Const.MAX_WASH_STAIN, dirtyWaterStainMultiplier)) : 1.0;
        // 浑水浸染受手动/临时湿度、干燥、全局倍率与外部修饰器共同调控
        modifier = climate.stainMultiplier() * dirtRate * stainFactor;
        if (modifier <= 0.0) return;
        if (actions.dirtyWaterIdleStain > 0.0) {
            soil.stain(
                current.dirty,
                // 将静止接触时间换算为染色量
                Const.IDLE_STAIN * Const.TICK_SECONDS / Const.STAIN_UNIT * modifier * actions.dirtyWaterIdleStain,
                Const.IDLE_CAP,
                current.waterColor
            );
        }
        // 按移动姿态选取浑水浸染倍率
        scale = swimming ? actions.dirtyWaterSwimStain : actions.dirtyWaterWalkStain;
        if (scale > 0.0 && canMove && walked > Const.MOVE_EPSILON) {
            soil.stain(
                current.dirty,
                // 按游泳或行走的距离折算染色量
                (swimming ? Const.SWIM_STAIN : Const.WALK_STAIN) * walked / Const.STAIN_UNIT * modifier * scale,
                Const.MOVING_CAP,
                current.waterColor
            );
        }
    }

    // 仅在介质激活且基础比例为正时回调策略，返回零重置取消会话，返回 NaN 中止失效会话的后续接触
    private static double effectiveWash(WashPolicy policy, int medium, boolean active, double baseFraction) {
        double factor;

        if (!active || !Double.isFinite(baseFraction) || baseFraction <= 0.0) return 0.0;
        if (policy == WashPolicy.Const.DEFAULT) return baseFraction;
        factor = policy.multiplier(medium, baseFraction);
        if (Double.isNaN(factor)) return WashPolicy.Const.ABORT;
        if (!Double.isFinite(factor) || factor <= 0.0) return 0.0;
        // 将外部策略倍率限制在配置上限内再作用于基础比例
        return baseFraction * Math.min(DirtyShoeConfig.Const.MAX_WASH_STAIN, factor);
    }

    // 推进单个清洗介质会话，静止时仅登记新接触像素基准
    private SoilState.WashSession wash(
        SoilState.WashSession session,
        List<SoilLayer> layers,
        boolean active,
        boolean[] mask,
        double distance,
        double fraction
    ) {
        if (!active || fraction <= 0.0) return null;
        if (session == null) session = new SoilState.WashSession(nextSeed());
        if (distance > Const.MOVE_EPSILON) session.wash(layers, mask, distance, fraction);
        else session.observe(layers, mask);
        return session;
    }

    // 递增生成子清洗会话的独立随机种子
    private long nextSeed() {
        // 推进独立的清洗随机种子
        seedCounter = seedCounter * 0x5deece66dL + 0xbL;
        return seedCounter;
    }
}
