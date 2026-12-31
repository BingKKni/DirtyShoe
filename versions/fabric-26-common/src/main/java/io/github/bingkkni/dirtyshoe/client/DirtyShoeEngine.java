package io.github.bingkkni.dirtyshoe.client;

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

// Fabric 26.x 客户端双模引擎：权威模式下仅驱动表现层，单边模式下委托 PlayerSimulation 模拟物理
public final class DirtyShoeEngine implements AutoCloseable {
    // 降雨强度常量
    public static final class Const {
        public static final double RAIN_LEVEL = 0.75; // 普通降雨潮湿强度
        public static final double THUNDER_LEVEL = 1.0; // 雷暴降雨潮湿强度

        private Const() {}
    }

    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    final WetParticles particles = new WetParticles();
    public final Map<UUID, RemotePlayerState> remoteVisuals = particles.visuals;
    public final DirtyShoeSession session = new DirtyShoeSession(this);
    public final GroundRules rules;
    private final PlayerSimulation simulation = new PlayerSimulation(soil, climate, System.nanoTime() ^ 0x517cc1b727220a95L);
    private final BlockPos.MutableBlockPos rainPos = new BlockPos.MutableBlockPos();
    private Object previousDimension;
    private int tick;
    public double ground = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    public double dirtRateMultiplier;
    public boolean showHudEffects;
    public boolean inWater;
    public boolean inLava;
    public MediumContact contact = MediumContact.Const.EMPTY;
    public volatile boolean refreshTextures;

    // 构造客户端模拟引擎并同步配置中的护甲沾灰开关
    public DirtyShoeEngine(GroundRules rules) {
        this.rules = rules;
        this.rules.invalidateCache();
        this.soil.armorCheck = rules.armorCheck();
        this.dirtRateMultiplier = rules.dirtRateMultiplier();
        this.showHudEffects = rules.showHudEffects();
    }

    // 切换护甲沾灰开关并重置所有进行中的清洗会话
    public void setArmorCheck(boolean enabled) {
        simulation.setArmorCheck(enabled);
    }

    // 本地配置接管护甲开关并清除旧存档覆盖值
    public void applyLocalArmorCheck(boolean enabled) {
        session.markLocalArmorOverrideCleared();
        simulation.applyLocalArmorCheck(enabled);
    }

    // 发生传送、重生或切维度时清空位移参考点、跳跃状态与清洗会话
    public void teleport() {
        particles.resetMotion();
        simulation.teleport();
    }

    // 获取水花位置使用的实体缩放
    static double particleScale(AbstractClientPlayer player) {
        return player.getScale();
    }

    // 玩家起跳时记录本次滞空起点并判断是否处于干燥环境
    public void jump() {
        if (!session.isServerHandled()) simulation.jump();
    }

    // 每客户端 tick 按双模状态执行表现层刷新或单边本地物理步进
    public void tick(Minecraft mc) {
        double groundFactor;
        double rainLevel;
        boolean allowLocal;
        boolean moving;
        boolean exposed;
        boolean canMove;
        boolean leftOuter;
        boolean rightOuter;
        DimensionClimate dimension;
        var player = mc.player;
        MediumContact currentContact;

        if (refreshTextures) {
            // 资源重载回调仅置位标记，在客户端主线程重读配置并重建材质缓存
            refreshTextures = false;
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
            if (previousDimension != null && !session.serverSynced) {
                equipment.pluginMemory.onDimensionChanged();
            }
            previousDimension = mc.level.dimension();
            teleport();
        }
        equipment.tick(mc);
        allowLocal = session.beforeTick(mc);
        leftOuter = player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        rightOuter = player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        if (session.serverSynced) {
            // 权威模式下仅采样皮肤遮罩、上报开关变化并按节流刷新本地动态皮肤
            textures.prepare(soil, equipment, false);
            soil.leftOuter = leftOuter;
            soil.rightOuter = rightOuter;
            session.sendSkinMaskIfChanged();
            if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
            return;
        }
        if (!allowLocal) {
            session.afterTick();
            return;
        }
        textures.prepare(soil, equipment, false);
        moving = simulation.isMovingTo(player.getX(), player.getY(), player.getZ());
        currentContact = FluidContact.sample(mc, rules, moving);
        rainPos.set(Mth.floor(player.getX()), Mth.floor(player.getBoundingBox().maxY), Mth.floor(player.getZ()));
        exposed = mc.level.isRainingAt(rainPos);
        rainLevel = exposed ? (mc.level.isThundering() ? Const.THUNDER_LEVEL : Const.RAIN_LEVEL) : 0.0;
        dimension = rules.config.dimensionClimate(mc.level.dimension().identifier().toString());
        groundFactor = rules.factor(DirtyShoeServer.resolveGroundState(mc.level, player));
        canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
            && !player.isSpectator() && !player.isSleeping();
        simulation.step(new PlayerSimulation.StepInput(
            player.getX(), player.getY(), player.getZ(),
            player.onGround(), false, player.isSprinting(), player.isSwimming(),
            player.isSpectator(), canMove, leftOuter, rightOuter,
            groundFactor, rainLevel, dimension.wet, dimension.dry, rules.config.rain, rules.config.actions,
            dirtRateMultiplier, currentContact, player.isOnFire(), PlayerSimulation.RuntimeModifiers.Const.NONE
        ));
        contact = simulation.contact;
        inWater = simulation.inWater;
        inLava = simulation.inLava;
        rain = simulation.rain;
        ground = simulation.ground;
        currentMultiplier = simulation.currentMultiplier;
        // 隔 tick 节流重建本地动态皮肤贴图以平衡实时性与显存上传开销
        if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
        session.afterTick();
    }

    // 关闭引擎：先保存单边缓存，再释放全部显存贴图与远端/护甲缓存
    @Override
    public void close() {
        session.saveLocalIfActive();
        textures.close();
        particles.clear();
        equipment.clear();
    }
}
