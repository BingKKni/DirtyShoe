package io.github.bingkkni.dirtyshoe.server;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在每个目标版本验证背包增量扫描与护甲身份隔离
class ArmorIdTrackerTest {
    // 无变动时仅检查已知带标签的槽，未通知的改动也会被周期复查发现
    @Test
    void stableInventoryKeepsOnlyTaggedSlotsUntilFallback() {
        int start = Integer.MAX_VALUE - 1;
        ArmorIdTracker.InventoryIndex index = new ArmorIdTracker.InventoryIndex();

        index.refresh(start, 0, 0, 0, 41);
        assertEquals(41, index.slots.cardinality());
        index.slots.clear();
        index.slots.set(12);
        // 横跨计数器回绕，验证兜底时间仍按经过的刻数判定
        for (int i = 1; i < ArmorIdTracker.Const.RESCAN_TICKS; i++) {
            index.refresh(start + i, 0, 0, 0, 41);
            assertEquals(1, index.slots.cardinality());
            assertTrue(index.slots.get(12));
        }
        index.refresh(start + ArmorIdTracker.Const.RESCAN_TICKS, 0, 0, 0, 41);
        assertEquals(41, index.slots.cardinality());
    }

    // 背包、菜单或槽数改变仅使当前玩家的索引失效
    @Test
    void inventoryAndMenuChangesInvalidateOnlyTheAffectedIndex() {
        ArmorIdTracker.InventoryIndex first = new ArmorIdTracker.InventoryIndex();
        ArmorIdTracker.InventoryIndex second = new ArmorIdTracker.InventoryIndex();

        first.refresh(0, 0, 0, 0, 41);
        second.refresh(0, 0, 0, 0, 41);
        second.slots.clear();
        first.slots.clear();
        first.refresh(1, 1, 0, 0, 41);
        assertEquals(41, first.slots.cardinality());
        first.slots.clear();
        first.refresh(2, 1, 1, 0, 41);
        assertEquals(41, first.slots.cardinality());
        first.slots.clear();
        first.refresh(3, 1, 1, 1, 41);
        assertEquals(41, first.slots.cardinality());
        first.refresh(4, 1, 1, 1, 9);
        assertEquals(9, first.slots.length());
        second.refresh(4, 0, 0, 0, 41);
        assertTrue(second.slots.isEmpty());
    }

    // 先登记穿戴件，背包再次暴露同一引用时不能把原件当成复制品
    @Test
    void equippedReferenceWinsOverEqualCopiesAcrossPlayers() {
        String id = UUID.randomUUID().toString();
        String equipped = new String("boots");
        String copy = new String("boots");
        Map<String, String> owners = new HashMap<>();

        assertFalse(ArmorIdTracker.duplicate(owners, id, equipped));
        assertFalse(ArmorIdTracker.duplicate(owners, id, equipped));
        assertTrue(ArmorIdTracker.duplicate(owners, id, copy));
        assertSame(equipped, owners.get(id));
        assertFalse(ArmorIdTracker.duplicate(owners, UUID.randomUUID().toString(), copy));
    }

    // 只接受完整的 UUID，拒绝短写、非十六进制字符和伪造分隔符
    @Test
    void malformedTagsCannotBecomeStorageKeys() {
        String id = UUID.randomUUID().toString();

        assertSame(id, ArmorIdTracker.validId(id));
        assertEquals(id, ArmorIdTracker.validId(id.toUpperCase()));
        assertNull(ArmorIdTracker.validId(null));
        assertNull(ArmorIdTracker.validId(""));
        assertNull(ArmorIdTracker.validId("1-2-3-4-5"));
        assertNull(ArmorIdTracker.validId(id.replace('-', '_')));
        assertNull(ArmorIdTracker.validId("g" + id.substring(1)));
        assertNull(ArmorIdTracker.validId(id + " "));
    }
}
