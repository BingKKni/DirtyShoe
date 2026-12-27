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
}
