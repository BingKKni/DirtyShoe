package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.phys.Vec3;

// 1.21 客户端主引擎：权威模式下仅驱动表现层与皮肤遮罩上报，单边模式委托 PlayerSimulation 本地模拟
public final class DirtyShoeEngine implements AutoCloseable {
    // 降雨强度常量
    public static final class Const {
        public static final double NORMAL_RAIN = 0.75; // 普通降雨湿度输入值
        public static final double THUNDER_RAIN = 1.0; // 雷暴降雨湿度输入值

        private Const() {}
    }

    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures;
    public final Climate climate = new Climate();
    public final PlayerSimulation simulation = new PlayerSimulation(soil, climate, System.nanoTime());
    public final Map<UUID, RemotePlayerState> remoteVisuals = new HashMap<>();
    public final DirtyShoeSession session;
    public final GroundRules rules;
    private final BlockPos.MutableBlockPos rainPos = new BlockPos.MutableBlockPos();
    private Vec3 previousPos;
    private Object previousDimension;
    private int tick;
    public double ground = 1.0;
    public double dimension = 1.0;
    public double rain;
    public double currentMultiplier = 1.0;
    public boolean inWater;
    public boolean inLava;
    public MediumContact contact = MediumContact.Const.EMPTY;
    public volatile boolean refreshTextures;

    // 构造客户端引擎并应用配置文件中的护甲沾灰开关
    public DirtyShoeEngine(GroundRules rules, ClientPlatform platform) {
        this.rules = rules;
        this.textures = new DirtyTextures(platform);
        this.session = new DirtyShoeSession(this, platform);
        this.rules.invalidateCache();
        this.soil.armorCheck = rules.armorCheck();
    }

    // 将共享模拟器的最新标量同步到公开字段供界面与指令读取
    private void syncFromSimulation() {
        ground = simulation.ground;
        dimension = simulation.dimension;
        rain = simulation.rain;
        currentMultiplier = simulation.currentMultiplier;
        inWater = simulation.inWater;
        inLava = simulation.inLava;
        contact = simulation.contact;
    }

    // 切换护甲沾灰开关并重置进行中的清洗会话
    public void setArmorCheck(boolean enabled) {
        simulation.setArmorCheck(enabled);
    }

    // 发生传送、重生或切维度时清空位移基点与全部清洗会话
    public void teleport() {
        previousPos = null;
        simulation.teleport();
    }

    // 代理服同连接切子服时先落盘旧单边进度，再完整重置会话与视觉缓存并重新敲门握手
    public void resetForServerSwitch() {
        session.saveLocalIfActive();
        textures.close();
        remoteVisuals.clear();
        equipment.clear();
        soil.clearSkinOnly();
        soil.boots = null;
        soil.leggings = null;
        soil.armorCheck = rules.armorCheck();
        climate.clear();
        teleport();
        previousDimension = null;
        syncFromSimulation();
        session.onPlayEnter();
    }

    // 玩家起跳时记录本次跳跃起点与干燥判定
    public void jump() {
        if (!session.serverSynced && !session.protocolMismatch) simulation.jump();
    }

    // 每客户端 tick 更新资源重载、装备与皮肤缓存，按会话模式决定仅表现或执行单边物理模拟
    public void tick(Minecraft mc) {
        double distSq;
        boolean moving;
        boolean canMove;
        boolean simulateLocal;
        var player = mc.player;
        Vec3 now;
        Vec3 delta;

        if (refreshTextures) {
            // 资源重载回调仅置位，切回渲染主线程后重读配置并重建材质缓存
            refreshTextures = false;
            rules.reload();
            textures.close();
            if (!session.serverSynced && !session.protocolMismatch) simulation.setArmorCheck(rules.armorCheck());
        }
        if (player == null || mc.level == null || mc.isPaused()) return;
        if (previousDimension != mc.level.dimension()) {
            if (previousDimension != null && !session.serverSynced) equipment.pluginMemory.onDimensionChanged();
            previousDimension = mc.level.dimension();
            teleport();
        }
        equipment.tick(mc);
        textures.prepare(soil, equipment, false);
        soil.leftOuter = player.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG);
        soil.rightOuter = player.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG);
        simulateLocal = session.beforeTick(mc);
        if (session.serverSynced && !session.protocolMismatch) {
            session.sendSkinMaskIfChanged();
            // 权威模式下仍按节流刷新本地动态皮肤贴图以反映远端视觉更新
            if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
            return;
        }
        if (session.protocolMismatch) return;
        if (!simulateLocal) {
            session.afterTick(mc);
            return;
        }
        now = player.position();
        delta = previousPos == null ? Vec3.ZERO : now.subtract(previousPos);
        previousPos = now;
        distSq = delta.lengthSqr();
        moving = distSq <= PlayerSimulation.Const.TELEPORT_DIST_SQ
            && distSq > PlayerSimulation.Const.MOVE_EPSILON * PlayerSimulation.Const.MOVE_EPSILON;
        contact = FluidContact.sample(mc, rules, moving);
        rainPos.set(Mth.floor(player.getX()), Mth.floor(player.getBoundingBox().maxY), Mth.floor(player.getZ()));
        rain = mc.level.isRainingAt(rainPos) ? (mc.level.isThundering() ? Const.THUNDER_RAIN : Const.NORMAL_RAIN) : 0.0;
        dimension = PlayerSimulation.dimensionFactor(GameAccess.name(mc.level.dimension()));
        ground = rules.groundFactor(mc.level, player.blockPosition(), player.getOnPos());
        canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
            && !player.isSpectator() && !player.isSleeping();
        simulation.step(new PlayerSimulation.StepInput(
            player.getX(), player.getY(), player.getZ(),
            player.onGround(), false, player.isSprinting(), player.isSwimming(),
            player.isSpectator(), canMove, soil.leftOuter, soil.rightOuter,
            ground, rain, dimension, rules.dirtRateMultiplier(), contact
        ));
        syncFromSimulation();
        // 隔 tick 节流重建本地动态皮肤贴图以平衡实时性与显存上传开销
        if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
        session.afterTick(mc);
    }

    // 关闭引擎：单边模式下先同步保存本地缓存，再释放贴图与缓存
    @Override
    public void close() {
        session.saveLocalIfActive();
        textures.close();
        remoteVisuals.clear();
        equipment.clear();
    }
}
