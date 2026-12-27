package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

// 按玩家缓存带标识的背包槽号，每次检查都以当前物品为准
final class ArmorIdTracker {
    // 背包索引刷新参数
    static final class Const {
        static final int RESCAN_TICKS = 100; // 兜底检测未通知背包变动的原地写入

        private Const() {}
    }

    // 仅记录槽号与变动计数，不持有玩家、容器或物品引用
    static final class InventoryIndex {
        final BitSet slots = new BitSet();
        private int lastScan;
        private int revision;
        private int menu;
        private int state;
        private int size = -1;

        // 原版直接替换物品不一定递增背包计数，同时观察菜单同步版本并定期全量复查
        void refresh(int tick, int revision, int menu, int state, int size) {
            if (this.revision == revision && this.menu == menu && this.state == state && this.size == size
                    && tick - lastScan < Const.RESCAN_TICKS) return;
            this.lastScan = tick;
            this.revision = revision;
            this.menu = menu;
            this.state = state;
            this.size = size;
            slots.clear();
            slots.set(0, size);
        }
    }

    private final Map<UUID, InventoryIndex> inventories = new HashMap<>();
    private final Map<String, ItemStack> owners = new Object2ObjectOpenHashMap<>();
    private final Set<ServerPlayer> changed = Collections.newSetFromMap(new IdentityHashMap<>());

    // 仅允许原版格式的 UUID 进入权威层，忽略异常标签且不在扫描期间改写它们
    static String validId(String id) {
        return DirtyShoeCodec.normalizeArmorId(id);
    }

    // 背包可能再次暴露穿戴槽，同一物品引用不算复制件
    static <T> boolean duplicate(Map<String, T> owners, String id, T stack) {
        T original = owners.putIfAbsent(id, stack);

        return original != null && original != stack;
    }

    // 离场或更换玩家实体后丢弃旧背包索引
    void forget(UUID uuid) {
        inventories.remove(uuid);
    }

    // 全员穿戴优先于任何背包及光标，未变动玩家的已知槽位也参与跨玩家去重
    void update(ServerAdapter adapter) {
        List<ServerPlayer> players = adapter.server.getPlayerList().getPlayers();

        try {
            for (ServerPlayer player : players) {
                if (!adapter.isRealPlayer(player.getUUID())) continue;
                checkEquipped(adapter, player, EquipmentSlot.FEET);
                checkEquipped(adapter, player, EquipmentSlot.LEGS);
            }
            for (ServerPlayer player : players) {
                if (!adapter.isRealPlayer(player.getUUID())) continue;
                checkInventory(adapter, player);
            }
            for (ServerPlayer player : changed) ServerAdapter.syncInventory(player);
        } finally {
            // 仅本次去重需要按引用判断物品身份
            owners.clear();
            changed.clear();
        }
    }

    // 穿戴槽每次直接检查，防止未触发背包变动通知的换装绑定到他人的脏污层
    private void checkEquipped(ServerAdapter adapter, ServerPlayer player, EquipmentSlot slot) {
        String id;
        ItemStack stack = player.getItemBySlot(slot);

        if (!DirtyShoeServer.eligibleForSlot(stack, slot)) return;
        id = validId(DirtyShoeServer.armorId(stack));
        if (id == null || !duplicate(owners, id, stack) || adapter.core.isArmorUnavailable(id)) return;
        adapter.separateEquipped(stack);
        id = validId(DirtyShoeServer.armorId(stack));
        if (id != null) owners.put(id, stack);
        changed.add(player);
    }

    // 变动时检查全部背包槽，否则仅复核带标识的槽位；光标独立于背包变动计数
    private void checkInventory(ServerAdapter adapter, ServerPlayer player) {
        Inventory inventory = player.getInventory();
        InventoryIndex index = inventories.computeIfAbsent(player.getUUID(), ignored -> new InventoryIndex());

        index.refresh(adapter.serverTicks, inventory.getTimesChanged(), player.containerMenu.containerId,
            player.containerMenu.getStateId(), inventory.getContainerSize());
        for (int i = index.slots.nextSetBit(0); i >= 0; i = index.slots.nextSetBit(i + 1)) {
            if (!checkStored(adapter, player, inventory.getItem(i))) index.slots.clear(i);
        }
        checkStored(adapter, player, player.containerMenu.getCarried());
    }

    // 仅剥离健康分片中的冲突副本，返回该槽是否仍需参与下次检查
    private boolean checkStored(ServerAdapter adapter, ServerPlayer player, ItemStack stack) {
        String id;

        if (!DirtyShoeServer.eligible(stack)) return false;
        id = validId(DirtyShoeServer.armorId(stack));
        if (id == null) return false;
        if (!duplicate(owners, id, stack) || adapter.core.isArmorUnavailable(id)) return true;
        if (DirtyShoeServer.removeArmorId(stack)) changed.add(player);
        return false;
    }
}
