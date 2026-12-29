package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.RemotePlayerState;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证远端水花等级经过实际协议往返后独立更新和回收
class WetParticlesTest {
    // 模拟服务端下发无护甲的玩家快照
    private static DirtyShoeProtocol.RemoteVisual visual(UUID id, int level) throws IOException {
        DirtyShoeProtocol.RemoteVisual packet = new DirtyShoeProtocol.RemoteVisual(id, true, new SoilLayer(),
            new SoilLayer(), null, null, null, null, level);

        return (DirtyShoeProtocol.RemoteVisual) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(packet));
    }

    // 早到快照允许等待实体，短暂出现后重新计时，离场后即使继续收包也只释放一次
    @Test
    void expireOnlyContinuouslyAbsentPlayers() throws IOException {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        WetParticles particles = new WetParticles();
        List<UUID> released = new ArrayList<>();

        particles.update(visual(first, 2));
        particles.update(visual(second, 0));
        for (int i = 1; i < WetParticles.Const.ABSENCE_GRACE_TICKS; i++) {
            particles.expireAbsent(Set.of(), released::add);
        }
        assertTrue(released.isEmpty());
        particles.expireAbsent(Set.of(first), released::add);
        assertEquals(List.of(second), released);
        for (int i = 1; i < WetParticles.Const.ABSENCE_GRACE_TICKS; i++) {
            particles.expireAbsent(Set.of(), released::add);
        }
        particles.update(visual(first, 3));
        particles.expireAbsent(Set.of(), released::add);
        particles.expireAbsent(Set.of(), released::add);
        assertEquals(List.of(second, first), released);
        assertTrue(particles.visuals.isEmpty());
    }

    // 隐藏、离场与断线不能影响其他在线玩家的缓存
    @Test
    void remoteLevelsAndRemoval() throws IOException {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        WetParticles particles = new WetParticles();
        RemotePlayerState state;

        particles.update(visual(first, 5));
        particles.update(visual(second, 2));
        state = particles.visuals.get(first);
        assertEquals(5, state.wetParticleLevel);
        particles.update(visual(first, 0));
        assertSame(state, particles.visuals.get(first));
        assertEquals(0, state.wetParticleLevel);
        particles.remove(first);
        assertEquals(1, particles.visuals.size());
        assertEquals(2, particles.visuals.get(second).wetParticleLevel);
        particles.clear();
        assertTrue(particles.visuals.isEmpty());
    }
    // 补偿沿实际移动方向前移且保持原版所需的竖直零速度
    @Test
    void movementCompensatesPositionAndFollowsHorizontalVelocity() {
        WetParticles.Splash still = WetParticles.sample(0, 1, 0, 0, 1, 0, 0, 0.5, 0, 0);
        WetParticles.Splash moving = WetParticles.sample(0, 1, 0.2, -0.1, 1, 0, 0, 0.5, 0, 0);

        assertTrue(moving.x() > still.x());
        assertTrue(moving.z() < still.z());
        assertEquals(0.15, moving.x() - still.x(), 1e-9);
        assertEquals(-0.075, moving.z() - still.z(), 1e-9);
        assertEquals(0.17, moving.vx(), 1e-9);
        assertEquals(-0.085, moving.vz(), 1e-9);
        assertEquals(0.0, moving.vy());
    }

    // 极值采样仍落在腿心附近且覆盖脚踝至小腿，体型缩放不改变竖直速度边界
    @Test
    void scatterStaysTightAroundBothLegsAcrossBodyDirections() {
        double centerX;
        double centerZ;
        WetParticles.Splash sample;

        for (double yaw : new double[]{0, Math.PI / 2, Math.PI}) {
            for (double side : new double[]{-1, 1}) {
                for (double edge : new double[]{-1, 1}) {
                    sample = WetParticles.sample(yaw, 1, 0, 0, side, edge, -edge, edge > 0 ? 1 : 0, edge, -edge);
                    // 将腿心旋转后验证散布不越过腿宽
                    centerX = side * Math.cos(yaw) * 0.12;
                    centerZ = side * Math.sin(yaw) * 0.12;
                    assertTrue(Math.abs(sample.x() - centerX) <= 0.046);
                    assertTrue(Math.abs(sample.z() - centerZ) <= 0.046);
                    assertTrue(sample.y() >= 0.06 && sample.y() <= 0.46);
                    assertEquals(0.0, sample.vy());
                }
            }
        }
        sample = WetParticles.sample(0, 2, 0, 0, 1, 0, 0, 0, 0, 0);
        assertEquals(0.24, sample.x(), 1e-9);
        assertEquals(0.12, sample.y(), 1e-9);
    }


}
