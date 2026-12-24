package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

// 1.21 客户端主物理驱动引擎，按游戏 tick 串联装备追踪、位移结算、流体/积雪清洗与贴图刷新
public final class DirtyShoeEngine implements AutoCloseable {
    // 当前流体清洗会话的介质类型状态码
    public static final class WashKind {
        public static final int NONE = 0; // 未处于流体清洗状态
        public static final int WATER = 1; // 清澈水体清洗
        public static final int LAVA = 2; // 岩浆高温灼清

        private WashKind() {}
    }

    // 单 tick 步长、位移判定阈值与环境倍率常量
    public static final class Const {
        public static final double TICK_SECONDS = 0.05; // 单个游戏 tick 对应的模拟秒数
        public static final double MOVE_EPSILON = 0.0001; // 判定玩家处于移动状态的最小位移阈值
        public static final double TELEPORT_DIST_SQ = 16.0; // 单 tick 位移平方超过此值即视为传送丢弃
        public static final double END_DIMENSION_FACTOR = 0.4; // 末地维度的环境湿度倍率
        public static final double NETHER_DIMENSION_FACTOR = 0.35; // 下界维度的环境湿度倍率
        public static final double SPRINT_FACTOR = 1.05; // 疾跑时的额外扬尘倍率
        public static final double CLEAN_WATER_WALK_FACTOR = 0.5; // 清水浅涉时普通地面沾灰折减倍率
        public static final double DRY_JUMP_FACTOR = 0.95; // 干燥跳跃落地时的沾灰折减倍率

        private Const() {}
    }

    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures;
    public final Climate climate = new Climate();
    public final Map<UUID, RemotePlayerState> remoteVisuals = new HashMap<>();
    public final DirtyShoeSession session;
    public final GroundRules rules;
    private final BlockPos.MutableBlockPos rainPos = new BlockPos.MutableBlockPos();
    private final boolean[] cleanScratch = new boolean[LegPixel.Const.COUNT];
    private Vec3 previous;
    private Object previousDimension;
    private boolean jumping;
    private boolean jumpDry;
    private double jumpDistance;
    private SoilState.WashSession wash;
    private SoilState.WashSession snowWash;
    private SoilState.WashSession powderSnowWash;
    private int washKind = WashKind.NONE;
    private int tick;
    public double ground = 1.0;
    public double dimension = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    public boolean inWater;
    public boolean inLava;
    public FluidContact contact = FluidContact.EMPTY;
    public volatile boolean refreshTextures;

    // 构造客户端模拟引擎并应用配置中的护甲沾灰开关
    public DirtyShoeEngine(GroundRules rules, ClientPlatform platform) {
        this.rules = rules;
        this.textures = new DirtyTextures(platform);
        this.session = new DirtyShoeSession(this, platform);
        this.rules.invalidateCache();
        this.soil.armorCheck = rules.armorCheck();
    }

    // 切换护甲沾灰开关并重置进行中的清洗会话，避免已记录的护甲层基准继续参与清洗
    public void setArmorCheck(boolean enabled) {
        if (soil.armorCheck == enabled) return;
        soil.armorCheck = enabled;
        resetWashSessions();
    }

    // 发生传送、重生或切维度时清零位移参考点、跳跃状态与全部清洗会话
    public void teleport() {
        previous = null;
        jumping = false;
        jumpDistance = 0.0;
        resetWashSessions();
    }

    // 清空水/岩浆、积雪与细雪的全部清洗会话
    private void resetWashSessions() {
        wash = null;
        washKind = WashKind.NONE;
        snowWash = null;
        powderSnowWash = null;
    }

    // 玩家起跳时记录本次跳跃起点并判断是否处于干燥环境
    public void jump() {
        jumping = true;
        jumpDistance = 0.0;
        jumpDry = !climate.moist(inWater, rain) && !inLava;
    }

    // 每客户端 tick 执行完整脏污物理、气候更新、清洗、浑水浸染与贴图节流重建
    public void tick(Minecraft mc) {
        double horizontal;
        double distance;
        double snowWet;
        double multiplier;
        double modifier;
        double walked;
        boolean moving;
        boolean exposed;
        boolean canMove;
        boolean anyClean;
        var player = mc.player;
        Vec3 now;
        Vec3 delta;

        if (refreshTextures) {
            // 资源重载回调只置位，在客户端线程清空材质与方块缓存
            refreshTextures = false;
            rules.invalidateCache();
            textures.close();
        }
        if (player == null || mc.level == null || mc.isPaused()) return;
        if (previousDimension != mc.level.dimension()) {
            if (previousDimension != null && !session.serverSynced) equipment.pluginMemory.onDimensionChanged();
            previousDimension = mc.level.dimension();
            teleport();
        }
        equipment.tick(mc);
        if (!session.beforeTick(mc)) {
            session.afterTick(mc);
            return;
        }
        textures.prepare(soil, equipment, false);
        soil.leftOuter = player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        soil.rightOuter = player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        // 计算本 tick 相对上一 tick 的三维位移，过大位移视为传送并清零
        now = player.position();
        delta = previous == null ? Vec3.ZERO : now.subtract(previous);
        previous = now;
        if (delta.lengthSqr() > Const.TELEPORT_DIST_SQ) {
            delta = Vec3.ZERO;
            jumping = false;
            jumpDistance = 0.0;
        }
        // 提取水平步距与三维总步距用于走路沾灰与水雪清洗结算
        horizontal = delta.horizontalDistance();
        distance = delta.length();
        moving = distance > Const.MOVE_EPSILON;
        contact = FluidContact.sample(mc, rules, moving);
        inWater = contact.hasWater;
        inLava = contact.hasLava;
        rainPos.set(Mth.floor(player.getX()), Mth.floor(player.getBoundingBox().maxY), Mth.floor(player.getZ()));
        exposed = mc.level.isRainingAt(rainPos);
        rain = exposed ? (mc.level.isThundering() ? 1.0 : 0.75) : 0.0;
        dimension = mc.level.dimension().equals(Level.END)
            ? Const.END_DIMENSION_FACTOR
            : mc.level.dimension().equals(Level.NETHER) ? Const.NETHER_DIMENSION_FACTOR : 1.0;
        // 综合踩雪与细雪提供的潮湿基础值并推进气候状态机
        snowWet = Math.max(contact.hasSnow ? 0.5 : 0.0, contact.hasPowderSnow ? 0.3 : 0.0);
        climate.tick(Const.TICK_SECONDS, inWater, inLava, contact.hasDirty, rain, dimension, moving, snowWet);
        ground = rules.factor(mc.level.getBlockState(player.getOnPos()));
        canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
            && !player.isSpectator() && !player.isSleeping();
        // 综合气候倍率、清水折减与疾跑扬尘得到本 tick 沾灰总倍率
        multiplier = climate.ordinaryMultiplier(ground)
            * (inWater && !contact.hasDirty ? Const.CLEAN_WATER_WALK_FACTOR : 1.0)
            * (player.isSprinting() ? Const.SPRINT_FACTOR : 1.0);
        currentMultiplier = multiplier;
        if (canMove) {
            if (jumping) {
                jumpDistance += horizontal;
                jumpDry &= !climate.moist(inWater, rain);
                if (player.onGround()) {
                    // 落地瞬间结算整段滞空水平距离；干燥跳跃额外触发浮尘抖落
                    soil.walk(jumpDistance, multiplier * (jumpDry ? Const.DRY_JUMP_FACTOR : 1.0));
                    if (jumpDry) soil.shake();
                    jumping = false;
                    jumpDistance = 0.0;
                } else if (inWater) {
                    jumping = false;
                    jumpDistance = 0.0;
                }
            } else if (player.onGround() && !player.isSwimming()) {
                soil.walk(horizontal, multiplier);
            }
        } else {
            jumping = false;
            jumpDistance = 0.0;
        }
        // 岩浆优先于水体清洗；水体仅允许非浑水像素执行清洗
        if (contact.hasLava) {
            beginWash(WashKind.LAVA);
            wash.observe(soil.layers(), contact.lava);
            if (!player.isSpectator()) wash.wash(soil.layers(), contact.lava, distance, 0.30);
        } else if (contact.hasWater) {
            anyClean = false;
            for (int i = 0; i < cleanScratch.length; i++) {
                cleanScratch[i] = contact.water[i] && !contact.dirty[i];
                anyClean |= cleanScratch[i];
            }
            if (anyClean) {
                beginWash(WashKind.WATER);
                wash.observe(soil.layers(), cleanScratch);
                if (!player.isSpectator() && horizontal > Const.MOVE_EPSILON) {
                    wash.wash(soil.layers(), cleanScratch, player.isSwimming() ? distance : horizontal, player.isSwimming() ? 0.01 : 0.05);
                }
            } else {
                wash = null;
                washKind = WashKind.NONE;
            }
        } else {
            wash = null;
            washKind = WashKind.NONE;
        }
        if (contact.hasSnow) {
            if (snowWash == null) snowWash = new SoilState.WashSession(System.nanoTime());
            snowWash.observe(soil.layers(), contact.snow);
            if (!player.isSpectator() && distance > Const.MOVE_EPSILON) {
                snowWash.wash(soil.layers(), contact.snow, distance, 0.02);
            }
        } else {
            snowWash = null;
        }
        if (contact.hasPowderSnow) {
            if (powderSnowWash == null) powderSnowWash = new SoilState.WashSession(System.nanoTime());
            powderSnowWash.observe(soil.layers(), contact.powderSnow);
            if (!player.isSpectator() && distance > Const.MOVE_EPSILON) {
                powderSnowWash.wash(soil.layers(), contact.powderSnow, distance, 0.05);
            }
        } else {
            powderSnowWash = null;
        }
        if (contact.hasDirty && !player.isSpectator()) {
            modifier = climate.stainMultiplier();
            // 静止浸泡浑水持续以较低覆盖上限缓慢染色
            soil.stain(contact.dirty, 0.008 * Const.TICK_SECONDS / 0.5 * modifier, 0.5, contact.waterColor);
            if (canMove && horizontal > Const.MOVE_EPSILON) {
                // 浑水中走动或游泳时按步距以更高覆盖上限加速浸染
                walked = player.isSwimming() ? distance : horizontal;
                soil.stain(contact.dirty, (player.isSwimming() ? 0.006 : 0.004) * walked / 0.5 * modifier, 0.8, contact.waterColor);
            }
        }
        // 隔 tick 节流重建本地动态皮肤贴图以平衡实时性与显存上传开销
        if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
        session.afterTick(mc);
    }

    // 切换或初始化指定流体类型的清洗会话，介质切换时重建会话避免旧基准污染
    private void beginWash(int kind) {
        if (wash == null || kind != washKind) {
            wash = new SoilState.WashSession(System.nanoTime());
            washKind = kind;
        }
    }

    // 关闭引擎：先冲刷断线同步，再释放全部原生动态贴图与远端/护甲缓存
    @Override
    public void close() {
        session.beforeDisconnect();
        textures.close();
        remoteVisuals.clear();
        equipment.clear();
    }
}
