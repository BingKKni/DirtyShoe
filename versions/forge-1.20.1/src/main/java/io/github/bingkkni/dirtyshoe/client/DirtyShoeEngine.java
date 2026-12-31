package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodCommands;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodStainTracker;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.ExtraGoreBridge;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.PlayerModelPart;

// Forge 1.20.1 客户端驱动引擎：双端模式仅负责渲染同步，单边模式委托 PlayerSimulation 本地模拟
public final class DirtyShoeEngine implements AutoCloseable {
    // 降雨强度常量
    public static final class Const {
        public static final double RAIN_NORMAL = 0.75; // 普通降雨环境强度
        public static final double RAIN_THUNDER = 1.0; // 雷暴降雨环境强度

        private Const() {}
    }

    public final SoilState soil = new SoilState(System.nanoTime());
    public final Climate climate = new Climate();
    public final PlayerSimulation simulation;
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final BloodStainTracker blood = new BloodStainTracker(this);
    final WetParticles particles = new WetParticles();
    public final Map<UUID, RemotePlayerState> remoteVisuals = particles.visuals;
    public final DirtyShoeSession session = new DirtyShoeSession(this);
    public final GroundRules rules;
    private final BlockPos.MutableBlockPos rainPos = new BlockPos.MutableBlockPos();
    private Object previousDimension;
    public double ground = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    public double dirtRateMultiplier = 1.0;
    public boolean showHudEffects;
    public boolean inWater;
    public boolean inLava;
    public MediumContact contact = MediumContact.Const.EMPTY;
    public volatile boolean refreshTextures;

    // 构造客户端引擎并绑定双端共用模拟步进器与配置倍率
    public DirtyShoeEngine(GroundRules rules) {
        this.rules = rules;
        rules.invalidateCache();
        this.soil.armorCheck = rules.armorCheck();
        this.dirtRateMultiplier = rules.dirtRateMultiplier();
        this.showHudEffects = rules.showHudEffects();
        this.simulation = new PlayerSimulation(soil, climate, System.nanoTime() ^ 0x9e3779b97f4a7c15L);
    }

    // 切换护甲沾灰开关并重置清洗会话
    public void setArmorCheck(boolean enabled) {
        simulation.setArmorCheck(enabled);
    }

    // 本地配置接管护甲开关并清除旧存档覆盖值
    public void applyLocalArmorCheck(boolean enabled) {
        session.markLocalArmorOverrideCleared();
        simulation.applyLocalArmorCheck(enabled);
    }

    // 发生传送、重生或切维度时重置位移参考点与清洗会话
    public void teleport() {
        particles.resetMotion();
        simulation.teleport();
    }

    // 获取水花位置使用的实体缩放
    static double particleScale(AbstractClientPlayer player) {
        return 1.0;
    }

    // 玩家起跳时在单边本地模式下通知共享步进器开启跳跃结算
    public void jump() {
        if (!session.isServerHandled()) simulation.jump();
    }

    // 从共享步进器同步最新状态指标到引擎公开字段
    private void syncMetricsFromSimulation() {
        ground = simulation.ground;
        rain = simulation.rain;
        currentMultiplier = simulation.currentMultiplier;
        inWater = simulation.inWater;
        inLava = simulation.inLava;
        contact = simulation.contact;
    }

    // 每客户端 tick 执行资源重载、装备追踪、双端视觉同步或单边本地物理步进
    public void tick(Minecraft mc) {
        double groundFactor;
        double rainLevel;
        boolean moving;
        boolean canMove;
        DimensionClimate dimension;
        var player = mc.player;

        if (refreshTextures) {
            // 重载回调只置位，配置重读与纹理释放延后至客户端主线程执行
            refreshTextures = false;
            LocalEffects.invalidateResourceCache();
            ExtraGoreBridge.invalidateAtlasCache();
            rules.reload();
            if (!session.isServerHandled()) {
                applyLocalArmorCheck(rules.armorCheck());
                showHudEffects = rules.showHudEffects();
                dirtRateMultiplier = rules.dirtRateMultiplier();
            }
            textures.close();
        }
        if (player == null || mc.level == null || mc.isPaused() || session.protocolMismatch) return;
        if (previousDimension != mc.level.dimension()) {
            if (previousDimension != null && !session.isServerHandled()) {
                equipment.pluginMemory.onDimensionChanged();
            }
            previousDimension = mc.level.dimension();
            teleport();
        }
        equipment.tick(mc);
        if (!session.beforeTick(mc)) {
            if (session.serverSynced && !player.isDeadOrDying()) {
                soil.leftOuter = player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
                soil.rightOuter = player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
                textures.prepare(soil, equipment, true);
                session.maybeSendSkinMask();
            }
            session.afterTick();
            return;
        }
        textures.prepare(soil, equipment, false);
        groundFactor = rules.factor(DirtyShoeServer.resolveGroundState(mc.level, player));
        moving = simulation.isMovingTo(player.getX(), player.getY(), player.getZ());
        contact = FluidContact.sample(mc, rules, moving);
        rainPos.set(Mth.floor(player.getX()), Mth.floor(player.getBoundingBox().maxY), Mth.floor(player.getZ()));
        rainLevel = mc.level.isRainingAt(rainPos) ? (mc.level.isThundering() ? Const.RAIN_THUNDER : Const.RAIN_NORMAL) : 0.0;
        dimension = rules.config.dimensionClimate(mc.level.dimension().location().toString());
        canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
            && !player.isSpectator() && !player.isSleeping();
        simulation.step(new PlayerSimulation.StepInput(
            player.getX(), player.getY(), player.getZ(),
            player.onGround(), false, player.isSprinting(), player.isSwimming(),
            player.isSpectator(), canMove,
            player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            groundFactor, rainLevel, dimension.wet, dimension.dry, rules.config.rain, rules.config.actions,
            dirtRateMultiplier, contact, player.isOnFire(), PlayerSimulation.RuntimeModifiers.Const.NONE
        ));
        syncMetricsFromSimulation();
        session.afterTick();
    }

    // 关闭引擎：单边模式下同步保存本地缓存，随后释放全部贴图与缓存
    @Override
    public void close() {
        session.saveLocalIfActive();
        blood.clear();
        BloodCommands.onPolicyChanged();
        textures.close();
        particles.clear();
        equipment.clear();
    }
}
