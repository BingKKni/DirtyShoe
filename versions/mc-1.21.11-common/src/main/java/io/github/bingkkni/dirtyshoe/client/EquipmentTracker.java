package io.github.bingkkni.dirtyshoe.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.JsonOps;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.Equippable;

// 1.21.11 客户端护甲追踪器：服务端同步模式按权威 ID 绑定，插件服单边模式交由 PluginArmorMemory 按规范签名追踪
public final class EquipmentTracker {
    // 护甲 ID 键名、签名缓存上限与装备槽位常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 服务端写入物品自定义数据的唯一 ID 键名
        public static final int SIGNATURE_CACHE_LIMIT = 512; // 规范签名 LRU 缓存最大条目数
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与追踪的靴子与护腿槽位

        private Const() {}
    }

    // 单件护甲标识及其独立脏污层绑定对
    public record Piece(String id, SoilLayer soil) {}

    // 用于 LRU 缓存查找的物品与组件补丁复合键
    private record SigKey(Item item, DataComponentPatch patch) {}

    private static final Map<CustomData, String> SERVER_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static WeakReference<HolderLookup.Provider> signatureRegistries = new WeakReference<>(null);
    private static final Map<SigKey, String> SIGNATURE_CACHE = new LinkedHashMap<>(128, 0.75f, true) {
        // 超出缓存上限时自动淘汰最久未访问条目
        @Override
        protected boolean removeEldestEntry(Map.Entry<SigKey, String> eldest) {
            return size() > Const.SIGNATURE_CACHE_LIMIT;
        }
    };

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    private final Map<String, Piece> pieces = new HashMap<>();
    public final Set<String> hydratedIds = new HashSet<>();
    private final Set<String> locallyModified = new HashSet<>();
    private final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private boolean synced;

    // 切换至服务端同步模式并清空单边模式残留状态，避免两个标识域混用
    public void serverMode() {
        if (!synced) {
            clear();
            synced = true;
        }
    }

    // 清空全部护甲追踪、水合标记与当前穿戴绑定
    public void clear() {
        pluginMemory.clearAll();
        pieces.clear();
        hydratedIds.clear();
        locallyModified.clear();
        equipped.clear();
    }

    // 接收服务端下发的护甲权威脏污数据并标记该护甲已完成水合
    public void hydrate(String id, SoilLayer soil) {
        if (id == null) return;
        pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())).soil().copyFrom(soil);
        hydratedIds.add(id);
    }

    // 标记当前穿戴中的护甲已被本地指令主动修改，允许上报清空后的空白层
    public void markEquippedModified() {
        for (Piece piece : equipped.values()) locallyModified.add(piece.id());
    }

    // 决定某件护甲是否应随 SyncSelf 上传：未水合的干净件暂不上传防覆盖服务端，曾脏过或已水合的件洗净后仍需上传空层
    public SoilLayer upload(Piece piece) {
        if (piece == null) return null;
        if (!piece.soil().isEmpty()) {
            // 一旦在本地变脏并准备上传，记入本地修改集合，确保后续洗回干净时能把空状态同步回服务端
            locallyModified.add(piece.id());
            return piece.soil();
        }
        return hydratedIds.contains(piece.id()) || locallyModified.contains(piece.id()) ? piece.soil() : null;
    }

    // 每客户端 tick 刷新当前穿戴护甲绑定；单边模式下同步扫描背包、外部容器、光标与周围掉落物
    public void tick(Minecraft mc) {
        double radius;
        double maxDistSqr;
        boolean external;
        String id;
        String signature;
        ItemStack stack;
        ItemStack boots;
        ItemStack legs;
        List<PluginArmorMemory.SlotEntry> entries;
        List<PluginArmorMemory.WorldDropSnapshot> drops;
        List<PluginArmorMemory.OtherPlayerPos> others;

        if (mc.player == null || mc.level == null) return;
        equipped.clear();
        if (synced) {
            for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
                stack = mc.player.getItemBySlot(slot);
                id = eligible(stack) ? serverId(stack) : "";
                if (!id.isEmpty()) equipped.put(stack, pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())));
            }
            return;
        }
        entries = new ArrayList<>();
        boots = mc.player.getItemBySlot(EquipmentSlot.FEET);
        legs = mc.player.getItemBySlot(EquipmentSlot.LEGS);
        add(entries, "feet", PluginArmorMemory.SlotKind.EQUIPPED_FEET, boots);
        add(entries, "legs", PluginArmorMemory.SlotKind.EQUIPPED_LEGS, legs);
        for (int i = 0; i < mc.player.getInventory().getContainerSize(); i++) {
            stack = mc.player.getInventory().getItem(i);
            if (stack != boots && stack != legs) {
                add(entries, "inventory/" + i, PluginArmorMemory.SlotKind.PLAYER_INVENTORY, stack);
            }
        }
        external = mc.player.containerMenu != mc.player.inventoryMenu;
        if (external) {
            for (int i = 0; i < mc.player.containerMenu.slots.size(); i++) {
                if (mc.player.containerMenu.slots.get(i).container != mc.player.getInventory()) {
                    add(
                        entries,
                        "external/" + mc.player.containerMenu.containerId + "/" + i,
                        PluginArmorMemory.SlotKind.EXTERNAL_CONTAINER,
                        mc.player.containerMenu.slots.get(i).getItem()
                    );
                }
            }
        }
        add(entries, "cursor", PluginArmorMemory.SlotKind.CURSOR, mc.player.containerMenu.getCarried());
        radius = pluginMemory.dropSearchRadius();
        // 预计算搜索半径平方用于快速筛除包围盒角落的远距实体
        maxDistSqr = radius * radius;
        drops = new ArrayList<>();
        for (ItemEntity drop : mc.level.getEntitiesOfClass(ItemEntity.class, mc.player.getBoundingBox().inflate(radius))) {
            if (drop.distanceToSqr(mc.player) > maxDistSqr) continue;
            signature = canonicalSignature(drop.getItem());
            if (signature == null) continue;
            // 右移换算掉落物所在区块坐标用于判断区块加载状态
            drops.add(new PluginArmorMemory.WorldDropSnapshot(
                drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(),
                drop.blockPosition().getX() >> 4, drop.blockPosition().getZ() >> 4
            ));
        }
        others = new ArrayList<>();
        for (var p : mc.level.players()) {
            if (p != mc.player) others.add(new PluginArmorMemory.OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
        }
        pluginMemory.tick(
            entries, external, mc.player.containerMenu.containerId, drops, others,
            mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.level.getChunkSource()::hasChunk
        );
        bind(boots, pluginMemory.equippedBoots(), "feet");
        bind(legs, pluginMemory.equippedLeggings(), "legs");
    }

    // 将单边记忆器中的护甲实例绑定到当前穿戴的 ItemStack 引用
    private void bind(ItemStack stack, PluginArmorMemory.Piece piece, String slot) {
        if (piece != null) {
            equipped.put(stack, new Piece("plugin/" + slot + "/" + System.identityHashCode(piece), piece.soil));
        }
    }

    // 若物品堆符合护甲条件且能计算出稳定签名，则加入槽位快照列表
    private static void add(List<PluginArmorMemory.SlotEntry> entries, String key, int slotKind, ItemStack stack) {
        String signature = canonicalSignature(stack);

        if (signature != null) entries.add(new PluginArmorMemory.SlotEntry(key, slotKind, signature));
    }

    // 按对象引用查找当前穿戴护甲对应的脏污绑定记录
    public Piece equipped(ItemStack stack) {
        return equipped.get(stack);
    }

    // 判断物品堆是否为带有装备渲染资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }

    // 读取并缓存服务端写入的护甲唯一 ID
    public static String serverId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return SERVER_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr(Const.ARMOR_ID_KEY, ""));
    }

    // 使用当前客户端世界注册表计算护甲规范签名
    public static String canonicalSignature(ItemStack stack) {
        var level = Minecraft.getInstance().level;

        if (!eligible(stack) || level == null) return null;
        return canonicalSignature(stack, level.registryAccess());
    }

    // 基于物品 ID 与组件补丁计算规范指纹（带注册表隔离的 LRU 缓存）
    public static String canonicalSignature(ItemStack stack, HolderLookup.Provider registries) {
        String cached;
        String computed;
        SigKey key;

        if (!eligible(stack) || registries == null) return null;
        key = new SigKey(stack.getItem(), stack.getComponentsPatch());
        synchronized (SIGNATURE_CACHE) {
            if (signatureRegistries.get() != registries) {
                SIGNATURE_CACHE.clear();
                signatureRegistries = new WeakReference<>(registries);
            } else {
                cached = SIGNATURE_CACHE.get(key);
                if (cached != null) return cached;
            }
        }
        computed = computeCanonicalSignature(stack, registries);
        if (computed != null) {
            synchronized (SIGNATURE_CACHE) {
                if (signatureRegistries.get() == registries) SIGNATURE_CACHE.put(key, computed);
            }
        }
        return computed;
    }

    // 剥离耐久度与 dirtyshoe_id 后将全部数据组件规范序列化并做 SHA-256 哈希
    private static String computeCanonicalSignature(ItemStack stack, HolderLookup.Provider registries) {
        ItemStack copy = stack.copy();
        CustomData data;
        CompoundTag tag;
        JsonElement json;

        // 忽略耐久变化与服务端 ID，确保同一件护甲磨损前后保持一致指纹
        copy.remove(DataComponents.DAMAGE);
        data = copy.get(DataComponents.CUSTOM_DATA);
        if (data != null) {
            tag = data.copyTag();
            tag.remove(Const.ARMOR_ID_KEY);
            if (tag.isEmpty()) copy.remove(DataComponents.CUSTOM_DATA);
            else copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
        try {
            json = DataComponentMap.CODEC.encodeStart(
                registries.createSerializationContext(JsonOps.INSTANCE),
                copy.getComponents()
            ).getOrThrow();
            return AtomicFiles.sha256Hex(BuiltInRegistries.ITEM.getKey(copy.getItem()) + "\n" + canonicalJson(json));
        } catch (RuntimeException ex) {
            // 编码失败时宁可返回 null 也不退化为有损签名，避免误合并不同护甲
            ClientRuntime.LOG.debug("Cannot fingerprint equipment", ex);
            return null;
        }
    }

    // 对 JSON 对象按字典序递归稳定序列化，消除字段插入顺序差异
    private static String canonicalJson(JsonElement value) {
        List<String> keys;
        StringJoiner out;

        if (value.isJsonObject()) {
            keys = new ArrayList<>(value.getAsJsonObject().keySet());
            Collections.sort(keys);
            out = new StringJoiner(",", "{", "}");
            for (String key : keys) {
                out.add(new JsonPrimitive(key) + ":" + canonicalJson(value.getAsJsonObject().get(key)));
            }
            return out.toString();
        }
        if (value.isJsonArray()) {
            out = new StringJoiner(",", "[", "]");
            for (JsonElement child : value.getAsJsonArray()) out.add(canonicalJson(child));
            return out.toString();
        }
        return value.toString();
    }
}
