package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 覆盖客户端装备淘汰和权威空层覆盖的边界
class EquipmentCacheTest {
    // 未上传条目不被淘汰，权威空层到达后释放本地保护
    @Test
    void pendingPieceSurvivesUntilAuthoritativeClear() {
        EquipmentTracker tracker = new EquipmentTracker();
        EquipmentTracker.Piece original;
        SoilLayer clean = new SoilLayer();

        tracker.serverMode();
        original = tracker.piece("pending");
        original.soil().hit(0, 0, true);
        tracker.upload(original);
        for (int i = 0; i < 512; i++) tracker.hydrate("piece/" + i, clean);
        assertSame(original, tracker.piece("pending"));
        tracker.hydrate("pending", clean);
        assertTrue(original.soil().isEmpty());
        assertSame(original.soil(), tracker.upload(original));
        for (int i = 0; i < 512; i++) tracker.hydrate("next/" + i, clean);
        assertNotSame(original, tracker.piece("pending"));
    }
}
