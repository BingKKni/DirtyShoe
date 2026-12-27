package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.WetParticleModel;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol.RemoteVisual;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;

// 每个连接独立管理远端视觉和在场玩家的水花预算
final class WetParticles {
    // 远端实体宽限期与水花散布参数
    static final class Const {
        static final int ABSENCE_GRACE_TICKS = 100; // 等待远端实体生成或重新进入视野的宽限期
        private static final double LEG_OFFSET = 0.12; // 腿心相对身体中轴的偏移
        private static final double SPREAD = 0.16; // 脚部水平散布半径
        private static final double HEIGHT = 0.58; // 腿部垂直散布范围
        private static final double SPEED = 0.035; // 水花初速度范围
        private static final double LIFT = 0.02; // 脚底离地偏移

        private Const() {}
    }

    // 单个实体的连续位置和发射进度
    private static final class Motion {
        final WetParticleModel model = new WetParticleModel();
        Vec3 previous;
        boolean visible;
    }

    final Map<UUID, RemotePlayerState> visuals = new HashMap<>();
    private final Map<UUID, Motion> motions = new HashMap<>();
    private final Set<UUID> present = new HashSet<>();

    // 同一玩家的视觉更新保留运动进度，隐藏水花时立即丢弃预算
    void update(RemoteVisual visual) {
        RemotePlayerState state = visuals.get(visual.playerUuid());

        if (state == null) visuals.put(visual.playerUuid(), new RemotePlayerState(visual));
        else state.update(visual);
        if (visual.wetParticleLevel() == 0) motions.remove(visual.playerUuid());
    }

    // 离场时同步释放视觉数据和发射进度
    void remove(UUID id) {
        visuals.remove(id);
        motions.remove(id);
    }

    // 传送后重建位移基线
    void resetMotion() {
        motions.clear();
    }

    // 连接或模式变化后不复用旧视觉
    void clear() {
        present.clear();
        visuals.clear();
        resetMotion();
    }

    // 实体缺席超时后同步回收远端视觉、水花预算和动态贴图
    void expireAbsent(Set<UUID> players, Consumer<UUID> release) {
        visuals.entrySet().removeIf(entry -> {
            UUID id = entry.getKey();

            if (!entry.getValue().expired(players.contains(id), Const.ABSENCE_GRACE_TICKS)) return false;
            motions.remove(id);
            release.accept(id);
            return true;
        });
    }

    // 本地读取实际绑定的方向键和跳跃键，远端只处理当前世界在场的同步玩家
    void tick(Minecraft mc, int localLevel, Consumer<UUID> release) {
        boolean input = mc.options.keyUp.isDown() || mc.options.keyDown.isDown() || mc.options.keyLeft.isDown()
            || mc.options.keyRight.isDown() || mc.options.keyJump.isDown();
        RemotePlayerState remote;

        for (Motion motion : motions.values()) motion.visible = false;
        drive(mc.player, localLevel, true, input);
        if (!visuals.isEmpty()) {
            for (AbstractClientPlayer player : mc.level.players()) {
                if (player == mc.player) continue;
                remote = visuals.get(player.getUUID());
                if (remote == null) continue;
                present.add(player.getUUID());
                drive(player, remote.wetParticleLevel, false, false);
            }
            expireAbsent(present, release);
            present.clear();
        }
        motions.values().removeIf(motion -> !motion.visible);
    }

    // 空中平飞和悬停没有远端按键可用，排除骑乘、攀爬和正常跳落
    private void drive(AbstractClientPlayer player, int level, boolean local, boolean input) {
        int count;
        double distance;
        boolean flying;
        Motion motion;
        Vec3 position = player.position();

        if (level <= 0 || player.isDeadOrDying()) return;
        motion = motions.computeIfAbsent(player.getUUID(), ignored -> new Motion());
        motion.visible = true;
        // 只累积连续的三维位移，排除瞬移
        distance = motion.previous == null ? 0.0 : position.distanceTo(motion.previous);
        if (distance * distance > PlayerSimulation.Const.TELEPORT_DIST_SQ) distance = 0.0;
        flying = player.isFallFlying() || player.getAbilities().flying
            || (!local && !player.onGround() && !player.isPassenger() && !player.onClimbable()
                && motion.previous != null && Math.abs(position.y - motion.previous.y) < PlayerSimulation.Const.MOVE_EPSILON);
        motion.previous = position;
        // 每个玩家只推进一次模型，发射量完全由模型预算决定
        count = motion.model.step(PlayerSimulation.Const.TICK_SECONDS, distance, level,
            player.isSpectator() || player.isInWater(), player.isSwimming(), flying,
            local ? input : distance > PlayerSimulation.Const.MOVE_EPSILON);
        if (count > 0) splash(player, count);
    }

    // 沿身体朝向分开双腿，在脚底至膝盖之间随机发射原版小水花
    private static void splash(AbstractClientPlayer player, int count) {
        double scale = DirtyShoeEngine.particleScale(player);
        double yaw = Math.toRadians(player.yBodyRot);
        double offsetX;
        double offsetZ;
        double side;
        RandomSource random = player.getRandom();

        // 将腿心偏移旋转到世界坐标
        offsetX = Math.cos(yaw) * Const.LEG_OFFSET;
        offsetZ = Math.sin(yaw) * Const.LEG_OFFSET;
        for (int i = 0; i < count; i++) {
            side = random.nextBoolean() ? 1.0 : -1.0;
            // 位置按体型缩放，初速度使用轻微水平散布和向上分量
            player.level().addParticle(ParticleTypes.SPLASH,
                player.getX() + scale * (side * offsetX + random.triangle(0, Const.SPREAD)),
                player.getY() + scale * (Const.LIFT + random.nextDouble() * Const.HEIGHT),
                player.getZ() + scale * (side * offsetZ + random.triangle(0, Const.SPREAD)),
                random.triangle(0, Const.SPEED), random.nextDouble() * Const.SPEED, random.triangle(0, Const.SPEED));
        }
    }
}
