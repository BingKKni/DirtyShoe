package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.phys.Vec3;

// Fabric 26.x 客户端双模引擎：权威模式下仅驱动表现层，单边模式下委托 PlayerSimulation 模拟物理
public final class DirtyShoeEngine implements AutoCloseable {
    // 降雨强弱与移动判定阈值常量
    public static final class Const {
        public static final double RAIN_LEVEL = 0.75; // 普通降雨潮湿强度
        public static final double THUNDER_LEVEL = 1.0; // 雷暴降雨潮湿强度
        public static final double MOVE_EPSILON_SQ = PlayerSimulation.Const.MOVE_EPSILON * PlayerSimulation.Const.MOVE_EPSILON; // 判定移动状态的最小位移平方阈值

        private Const() {}
    }

    public final SoilState soil = new SoilState(System.nanoTime());
    public final EquipmentTracker equipment = new EquipmentTracker();
    public final DirtyTextures textures = new DirtyTextures();
    public final Climate climate = new Climate();
    public final Map<UUID, RemotePlayerState> remoteVisuals = new HashMap<>();
    public final DirtyShoeSession session = new DirtyShoeSession(this);
    public final GroundRules rules;
    private final PlayerSimulation simulation = new PlayerSimulation(soil, climate, System.nanoTime() ^ 0x517cc1b727220a95L);
    private final BlockPos.MutableBlockPos rainPos = new BlockPos.MutableBlockPos();
    private Vec3 lastPos;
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

    // 构造客户端模拟引擎并同步配置中的护甲沾灰开关
    public DirtyShoeEngine(GroundRules rules) {
        this.rules = rules;
        this.rules.invalidateCache();
        this.soil.armorCheck = rules.armorCheck();
    }

    // 切换护甲沾灰开关并重置所有进行中的清洗会话
    public void setArmorCheck(boolean enabled) {
        simulation.setArmorCheck(enabled);
    }

    // 发生传送、重生或切维度时清空位移参考点、跳跃状态与清洗会话
    public void teleport() {
        lastPos = null;
        simulation.teleport();
    }

    // 玩家起跳时记录本次滞空起点并判断是否处于干燥环境
    public void jump() {
        if (!session.serverSynced && !session.protocolMismatch) simulation.jump();
    }

    // 每客户端 tick 按双模状态执行表现层刷新或单边本地物理步进
    public void tick(Minecraft mc) {
        double groundFactor;
        double rainLevel;
        double dimensionFactor;
        boolean allowLocal;
        boolean moving;
        boolean exposed;
        boolean canMove;
        boolean leftOuter;
        boolean rightOuter;
        var player = mc.player;
        Vec3 now;
        MediumContact currentContact;

        if (refreshTextures) {
            // 资源重载回调仅置位标记，在客户端主线程重读配置并重建材质缓存
            refreshTextures = false;
            rules.reload();
            if (!session.serverSynced) soil.armorCheck = rules.armorCheck();
            textures.close();
        }
        if (player == null || mc.level == null || mc.isPaused()) return;
        if (previousDimension != mc.level.dimension()) {
            if (previousDimension != null && !session.serverSynced && !session.protocolMismatch) {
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
            session.sendSkinIfChanged();
            if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
            return;
        }
        if (!allowLocal) {
            session.afterTick(mc);
            return;
        }
        textures.prepare(soil, equipment, false);
        now = player.position();
        moving = lastPos != null && now.distanceToSqr(lastPos) > Const.MOVE_EPSILON_SQ;
        lastPos = now;
        currentContact = FluidContact.sample(mc, rules, moving);
        rainPos.set(Mth.floor(player.getX()), Mth.floor(player.getBoundingBox().maxY), Mth.floor(player.getZ()));
        exposed = mc.level.isRainingAt(rainPos);
        rainLevel = exposed ? (mc.level.isThundering() ? Const.THUNDER_LEVEL : Const.RAIN_LEVEL) : 0.0;
        dimensionFactor = PlayerSimulation.dimensionFactor(mc.level.dimension().identifier().toString());
        groundFactor = rules.factor(DirtyShoeServer.resolveGroundState(mc.level, player));
        canMove = !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
            && !player.isSpectator() && !player.isSleeping();
        simulation.step(new PlayerSimulation.StepInput(
            now.x, now.y, now.z,
            player.onGround(), false, player.isSprinting(), player.isSwimming(),
            player.isSpectator(), canMove, leftOuter, rightOuter,
            groundFactor, rainLevel, dimensionFactor, rules.dirtRateMultiplier(), currentContact
        ));
        contact = simulation.contact;
        inWater = simulation.inWater;
        inLava = simulation.inLava;
        rain = simulation.rain;
        dimension = simulation.dimension;
        ground = simulation.ground;
        currentMultiplier = simulation.currentMultiplier;
        // 隔 tick 节流重建本地动态皮肤贴图以平衡实时性与显存上传开销
        if ((++tick & 1) == 0 || !textures.hasLocalSkin()) textures.rebuildLocalSkin(soil);
        session.afterTick(mc);
    }

    // 关闭引擎：先保存单边缓存，再释放全部显存贴图与远端/护甲缓存
    @Override
    public void close() {
        session.beforeDisconnect();
        textures.close();
        remoteVisuals.clear();
        equipment.clear();
    }
}
