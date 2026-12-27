package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证客户端装备缓存在服务端权威模式下的 LRU 淘汰与视觉刷新行为
class EquipmentCacheTest {
    // 切换至服务端模式后清空临时状态，超上限时按访问顺序淘汰非穿戴条目
    @Test
    void serverModeResetsAndEvictsOldestInactiveEntries() {
        String id = "abcdefab-1234-1234-1234-123456789010";
        EquipmentTracker tracker = new EquipmentTracker();
        EquipmentTracker.Piece first;
        SoilLayer soil = new SoilLayer();

        assertFalse(tracker.isServerMode());
        tracker.serverMode();
        assertTrue(tracker.isServerMode());
        soil.hit(0, 0x112233, false);
        tracker.applyRemoteArmor(id.toUpperCase(), soil);
        first = tracker.piece(id);
        assertEquals(0x112233, first.soil().tint[0]);
        for (int i = 0; i < 300; i++) tracker.applyRemoteArmor(new UUID(0, i).toString(), new SoilLayer());
        assertNotSame(first, tracker.piece(id));
        tracker.clear();
        assertFalse(tracker.isServerMode());
        assertSame(tracker.piece(id), tracker.piece(id));
    }
}
