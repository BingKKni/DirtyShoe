package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import java.util.List;

// 双端共用的单玩家脏污物理步进器，统一驱动位移沾灰、跳跃抖落、气候与多介质清洗浸染
public final class PlayerSimulation {
    // 步进时长、位移阈值、维度系数与介质清洗浸染参数常量
    public static final class Const {
        public static final double TICK_SECONDS = 0.05; // 单个游戏 tick 对应的模拟秒数
        public static final double MOVE_EPSILON = 0.0001; // 判定移动状态的最小位移阈值
        public static final double TELEPORT_DIST_SQ = 16.0; // 单 tick 位移平方超过此阈值即视为传送
        public static final double END_DIMENSION_FACTOR = 0.4; // 末地维度环境湿度倍率
        public static final double NETHER_DIMENSION_FACTOR = 0.35; // 下界维度环境湿度倍率
        public static final double SPRINT_FACTOR = 1.05; // 疾跑时的额外扬尘倍率
        public static final double CLEAN_WATER_WALK_FACTOR = 0.5; // 清水浅涉时地面沾灰折减倍率
        public static final double DRY_JUMP_FACTOR = 0.95; // 干燥跳跃落地时的沾灰折减倍率
        public static final double LAVA_WASH = 0.30; // 岩浆清洗比例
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

        private Const() {}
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
        double dirtRateMultiplier,
        MediumContact contact
    ) {}

    private long seedCounter;
    private double prevX;
    private double prevY;
    private double prevZ;
    private double jumpDistance;
    public double ground = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    private boolean hasPrevious;
    private boolean wasOnGround = true;
    private boolean jumping;
    private boolean jumpDry;
    public boolean inWater;
    public boolean inLava;
    public final SoilState soil;
    public final Climate climate;
    private final boolean[] clean = new boolean[LegPixel.Const.COUNT];
    private final boolean[] cauldron = new boolean[LegPixel.Const.COUNT];
    private SoilState.WashSession waterSession;
    private SoilState.WashSession cauldronSession;
    private SoilState.WashSession lavaSession;
    private SoilState.WashSession snowSession;
    private SoilState.WashSession powderSession;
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
        jumping = false;
        jumpDistance = 0.0;
        resetWashSessions();
    }

    // 重置全部介质清洗会话的基准与未结算步距
    public void resetWashSessions() {
        waterSession = null;
        cauldronSession = null;
        lavaSession = null;
        snowSession = null;
        powderSession = null;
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
        contact = MediumContact.Const.EMPTY;
    }

    // 记录起跳起点并判定本段跳跃是否处于干燥环境
    public void jump() {
        jumping = true;
        jumpDistance = 0.0;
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
        dy = y - prevY;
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
        double multiplier;
        boolean moving;
        MediumContact current;
        RainSettings settings;

        soil.leftOuter = input.leftOuter();
        soil.rightOuter = input.rightOuter();
        if (Double.isFinite(input.x()) && Double.isFinite(input.y()) && Double.isFinite(input.z())) {
            squared = displacementSquared(input.x(), input.y(), input.z());
            if (squared > Const.TELEPORT_DIST_SQ) {
                // 超阈值瞬移丢弃本步位移并重置清洗会话
                resetWashSessions();
                jumping = false;
                jumpDistance = 0.0;
            } else if (hasPrevious) {
                // 水平步距驱动行走沾灰，三维步距用于游泳、锅内与积雪清洗
                horizontal = Math.hypot(input.x() - prevX, input.z() - prevZ);
                distance = Math.sqrt(squared);
            }
            prevX = input.x();
            prevY = input.y();
            prevZ = input.z();
            hasPrevious = true;
        }
        moving = distance > Const.MOVE_EPSILON;
        current = input.contact() == null ? MediumContact.Const.EMPTY : input.contact();
        contact = current;
        inWater = current.hasWater;
        inLava = current.hasLava;
        rain = Double.isFinite(input.rain()) ? input.rain() : 0.0;
        settings = input.rainSettings() == null ? new RainSettings() : input.rainSettings();
        ground = Double.isFinite(input.groundFactor()) ? SurfaceRules.clampFactor(input.groundFactor()) : 1.0;
        dirtRate = Double.isFinite(input.dirtRateMultiplier()) ? SurfaceRules.clampFactor(input.dirtRateMultiplier()) : 1.0;
        // 综合踩雪与细雪基础潮湿度推进气候状态机
        snowWet = Math.max(
            current.hasSnow ? Const.SNOW_WETNESS : 0.0,
            current.hasPowderSnow ? Const.POWDER_SNOW_WETNESS : 0.0
        );
        climate.tick(Const.TICK_SECONDS, inWater, inLava, current.hasDirty, rain,
            input.dimensionWet(), input.dimensionDry(), moving, snowWet, settings);
        // 合成气候倍率、清水折减、疾跑扬尘与全局配置脏污倍率
        multiplier = climate.ordinaryMultiplier(ground)
            * (inWater && !current.hasDirty ? Const.CLEAN_WATER_WALK_FACTOR : 1.0)
            * (input.sprinting() ? Const.SPRINT_FACTOR : 1.0)
            * dirtRate;
        // 仅在实际淋雨时叠加对应天气倍率
        if (rain > 0.0) multiplier *= rain >= 1.0 ? settings.thunderDirtMultiplier : settings.rainDirtMultiplier;
        currentMultiplier = multiplier;
        // 服务端无客户端跳跃回调时通过离地边沿检测自动开启跳跃结算
        if (input.canMove() && !jumping && input.jumping() && wasOnGround && !input.onGround()) {
            jump();
        }
        wasOnGround = input.onGround();
        if (input.canMove()) {
            if (jumping) {
                // 累计本次腾空期间的水平距离
                jumpDistance += horizontal;
                jumpDry &= !climate.moist(inWater, rain) && !inLava;
                if (input.onGround()) {
                    // 落地瞬间一次性结算滞空水平距离；干燥跳跃额外抖落少量浮尘
                    soil.walk(jumpDistance, multiplier * (jumpDry ? Const.DRY_JUMP_FACTOR : 1.0));
                    if (jumpDry) soil.shake();
                    jumping = false;
                    jumpDistance = 0.0;
                } else if (inWater) {
                    jumping = false;
                    jumpDistance = 0.0;
                }
            } else if (input.onGround() && !input.swimming()) {
                soil.walk(horizontal, multiplier);
            }
        } else {
            jumping = false;
            jumpDistance = 0.0;
        }
        tickContacts(current, input.spectator(), input.swimming(), input.canMove(), horizontal, distance, dirtRate);
    }

    // 独立结算流体、炼药锅与积雪接触的清洗和浑水沉积逻辑
    public void tickContacts(
        MediumContact current,
        boolean spectator,
        boolean swimming,
        boolean canMove,
        double horizontal,
        double distance,
        double dirtRateMultiplier
    ) {
        double walked;
        double dirtRate;
        double modifier;
        boolean anyClean = false;
        boolean anyCauldron = false;
        boolean clearWater;
        List<SoilLayer> layers;

        if (spectator || current == null || current == MediumContact.Const.EMPTY || current.isEmpty()) {
            resetWashSessions();
            return;
        }
        walked = swimming ? distance : horizontal;
        layers = soil.layers();
        if (current.hasWater && !current.hasLava) {
            // 浑水仅参与浸染，不能同时清洗同一接触像素
            for (int i = 0; i < clean.length; i++) {
                clearWater = current.water[i] && !current.dirty[i];
                clean[i] = clearWater && !current.cauldron[i];
                cauldron[i] = clearWater && current.cauldron[i];
                anyClean |= clean[i];
                anyCauldron |= cauldron[i];
            }
        }
        lavaSession = wash(lavaSession, layers, current.hasLava, current.lava, distance, Const.LAVA_WASH);
        waterSession = wash(waterSession, layers, anyClean, clean, walked, swimming ? Const.SWIM_WASH : Const.WATER_WASH);
        // 锅内跳跃按三维步距清洗，单独累计以免垂直位移转入普通涉水预算
        cauldronSession = wash(cauldronSession, layers, anyCauldron, cauldron, distance, Const.WATER_WASH);
        snowSession = wash(snowSession, layers, current.hasSnow, current.snow, distance, Const.SNOW_WASH);
        powderSession = wash(powderSession, layers, current.hasPowderSnow, current.powderSnow, distance, Const.POWDER_WASH);
        if (!current.hasDirty) return;
        dirtRate = Double.isFinite(dirtRateMultiplier) ? SurfaceRules.clampFactor(dirtRateMultiplier) : 1.0;
        // 浑水浸染受手动湿度、干燥与全局脏污倍率共同调控
        modifier = climate.stainMultiplier() * dirtRate;
        soil.stain(
            current.dirty,
            // 将静止接触时间换算为染色量
            Const.IDLE_STAIN * Const.TICK_SECONDS / Const.STAIN_UNIT * modifier,
            Const.IDLE_CAP,
            current.waterColor
        );
        if (canMove && walked > Const.MOVE_EPSILON) {
            soil.stain(
                current.dirty,
                // 按游泳或行走的距离折算染色量
                (swimming ? Const.SWIM_STAIN : Const.WALK_STAIN) * walked / Const.STAIN_UNIT * modifier,
                Const.MOVING_CAP,
                current.waterColor
            );
        }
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
        if (!active) return null;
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
