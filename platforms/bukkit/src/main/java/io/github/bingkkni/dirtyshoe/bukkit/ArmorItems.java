package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

// 通过插件持久化容器与模组共享字符串标识
final class ArmorItems {
    // 玩家背包固定槽位和协议键
    private static final class Const {
        static final NamespacedKey ID = new NamespacedKey("dirtyshoe", "id"); // 客户端读取的插件标识
        static final int FEET = 36; // 靴子在玩家背包中的槽号
        static final int LEGS = 37; // 护腿在玩家背包中的槽号

        static final int RESCAN = 100; // 背包兜底检查周期
        static final int CURSOR = -1; // 光标虚拟槽位

        private Const() {}
    }

    // 仅冲突时读取缓存槽位的当前物品
    private record Source(Player player, int slot) {
        // 光标与普通槽位使用各自的物品接口
        ItemStack item() {
            return slot == Const.CURSOR ? player.getItemOnCursor() : player.getInventory().getItem(slot);
        }
    }

    private final Map<UUID, Map<Integer, String>> bags = new HashMap<>();

    // 背包变化和离线时丢弃索引
    void invalidate(UUID player) {
        bags.remove(player);
    }

    // 自定义组件优先于原版名称
    static EquipmentSlot slot(ItemStack item) {
        EquipmentSlot custom;
        String name;

        if (item == null || item.getType().isAir()) return null;
        custom = item.hasItemMeta() ? PlatformApi.slot(item.getItemMeta()) : null;
        if (custom != null) return custom;
        name = item.getType().name();
        if (name.endsWith("_BOOTS")) return EquipmentSlot.FEET;
        if (name.endsWith("_LEGGINGS")) return EquipmentSlot.LEGS;
        return null;
    }

    // 只接受规范的完整标识
    static String read(PersistentDataContainer data) {
        if (!data.has(Const.ID, PersistentDataType.STRING)) return null;
        return DirtyShoeCodec.normalizeArmorId(data.get(Const.ID, PersistentDataType.STRING));
    }

    // 禁止改写其他插件字段
    static void write(PersistentDataContainer data, String id) {
        id = DirtyShoeCodec.normalizeArmorId(id);
        if (id == null) data.remove(Const.ID);
        else data.set(Const.ID, PersistentDataType.STRING, id);
    }

    // 仅读取符合当前穿戴槽位的物品
    static String id(ItemStack item, EquipmentSlot expected) {
        EquipmentSlot actual;

        if (item == null || !item.hasItemMeta()) return null;
        actual = slot(item);
        if (actual != EquipmentSlot.FEET && actual != EquipmentSlot.LEGS || expected != null && expected != actual) return null;
        return read(item.getItemMeta().getPersistentDataContainer());
    }

    // 将修改后的元数据写回物品副本
    private static boolean change(ItemStack item, String id) {
        ItemMeta meta = item.getItemMeta();

        if (meta == null) return false;
        write(meta.getPersistentDataContainer(), id);
        return item.setItemMeta(meta);
    }

    // 分配和洗净共用槽位与损坏检查
    static String edit(DirtyShoeServerCore core, Player player, int index, boolean assign) {
        PlayerInventory inventory = player.getInventory();
        EquipmentSlot expected = index == DirtyShoeServerCore.Slot.BOOTS ? EquipmentSlot.FEET : EquipmentSlot.LEGS;
        ItemStack item = inventory.getItem(expected);
        String id = id(item, expected);

        if (slot(item) != expected || id != null && core.isArmorUnavailable(id)) return null;
        if (assign && id != null) return id;
        if (!assign && id == null) return null;
        if (assign) id = core.newArmorId();
        if (id == null || !change(item, assign ? id : null)) return null;
        inventory.setItem(expected, item);
        return id;
    }

    // 穿戴槽全服优先，遍历背包时跳过重复暴露的穿戴槽
    void deduplicate(DirtyShoeServerCore core, Collection<? extends Player> players, int tick) {
        Set<String> seen = new HashSet<>();
        Map<String, Source> sources = new HashMap<>();
        Source previous;
        Source current;
        UUID playerId;
        PlayerInventory inventory;
        ItemStack item;
        Map<Integer, String> index;
        String key;

        for (Player player : players) {
            inventory = player.getInventory();
            for (int i = Const.FEET; i <= Const.LEGS; i++) {
                item = inventory.getItem(i);
                if (duplicate(core, seen, item, i == Const.FEET ? EquipmentSlot.FEET : EquipmentSlot.LEGS)) inventory.setItem(i, item);
            }
        }
        for (Player player : players) {
            inventory = player.getInventory();
            playerId = player.getUniqueId();
            // 按玩家哈希错开兜底扫描
            if (Math.floorMod(tick + playerId.hashCode(), Const.RESCAN) == 0) invalidate(playerId);
            index = bags.computeIfAbsent(playerId, ignored -> scan(player));
            for (var entry : index.entrySet()) {
                key = entry.getValue();
                current = new Source(player, entry.getKey());
                if (!seen.contains(key)) {
                    previous = sources.putIfAbsent(key, current);
                    if (previous == null) continue;
                    // 旧槽位被其他插件移走时，不能把唯一剩余物品判成副本
                    if (!key.equals(id(previous.item(), null))) {
                        invalidate(previous.player().getUniqueId());
                        sources.put(key, current);
                        continue;
                    }
                }
                if (core.isArmorUnavailable(key)) continue;
                // 重新读取待删除槽位，避免清掉已换入的其他装备
                item = current.item();
                if (key.equals(id(item, null)) && change(item, null)) {
                    if (entry.getKey() == Const.CURSOR) player.setItemOnCursor(item);
                    else inventory.setItem(entry.getKey(), item);
                }
                invalidate(playerId);
            }
        }
    }

    // 只索引带有效标识的非穿戴槽
    private static Map<Integer, String> scan(Player player) {
        PlayerInventory inventory = player.getInventory();
        Map<Integer, String> index = new HashMap<>();
        String key;

        for (int i = Const.CURSOR; i < inventory.getSize(); i++) {
            if (i == Const.FEET || i == Const.LEGS) continue;
            key = id(i == Const.CURSOR ? player.getItemOnCursor() : inventory.getItem(i), null);
            if (key != null) index.put(i, key);
        }
        return index;
    }

    // 保留不可访问分片中的所有标签
    private static boolean duplicate(DirtyShoeServerCore core, Set<String> seen, ItemStack item, EquipmentSlot expected) {
        String id = id(item, expected);

        return id != null && !seen.add(id) && !core.isArmorUnavailable(id) && change(item, null);
    }
}
