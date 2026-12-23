package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;

// Forge 1.20.1 客户端护甲追踪器：双端模式按服务端 NBT ID 绑定，单边模式按规范 NBT + ForgeCaps 指纹追踪
public final class EquipmentTracker {
    // 护甲 NBT 键名与追踪槽位常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 服务端写入根 NBT 的护甲唯一 ID 键名
        public static final String DAMAGE_KEY = "Damage"; // 计算规范指纹时需排除的耐久损耗 NBT 键名
        public static final String FORGE_CAPS_KEY = "ForgeCaps"; // 纳入规范指纹的 Forge 能力数据键名
        public static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与追踪的脚部与腿部槽位

        private Const() {}
    }

    // 单件护甲标识及其独立脏污层绑定对
    public record Piece(String id, SoilLayer soil) {}

    // 弱缓存的护甲规范签名校验快照，快速检测 NBT 引用或键值变更
    private record CachedSignature(Item item, CompoundTag tagRef, int keyCount, int tagHash, String signature) {}

    private static final String[] INV_KEYS = buildInventoryKeys();
    private static final ThreadLocal<WeakHashMap<ItemStack, CachedSignature>> SIGNATURE_CACHE =
        ThreadLocal.withInitial(WeakHashMap::new);

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    private final Map<String, Piece> pieces = new HashMap<>();
    public final Set<String> hydratedIds = new HashSet<>();
    private final Set<String> locallyModified = new HashSet<>();
    private final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private PluginArmorMemory.Piece lastPluginBoots;
    private PluginArmorMemory.Piece lastPluginLegs;
    private Piece cachedPluginBootsPiece;
    private Piece cachedPluginLegsPiece;
    private boolean synced;

    // 预生成常用背包槽位键字符串表，避免每 tick 反复拼接字符串产生临时对象
    private static String[] buildInventoryKeys() {
        String[] keys = new String[64];

        for (int i = 0; i < keys.length; i++) keys[i] = "inventory/" + i;
        return keys;
    }

    // 切入服务端同步模式并清空单边模式残留追踪状态
    public void serverMode() {
        if (!synced) {
            clear();
            synced = true;
        }
    }

    // 清空全部护甲脏污缓存、水合记录、穿戴映射与单边缓存对象
    public void clear() {
        pluginMemory.clearAll();
        pieces.clear();
        hydratedIds.clear();
        locallyModified.clear();
        equipped.clear();
        lastPluginBoots = null;
        lastPluginLegs = null;
        cachedPluginBootsPiece = null;
        cachedPluginLegsPiece = null;
    }

    // 应用服务端下发的护甲权威脏污数据并记录已完成水合
    public void hydrate(String id, SoilLayer soil) {
        if (id == null) return;
        pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())).soil().copyFrom(soil);
        hydratedIds.add(id);
    }

    // 标记当前穿戴中的护甲已被指令主动修改，允许上报清空后的空白层
    public void markEquippedModified() {
        for (Piece piece : equipped.values()) locallyModified.add(piece.id());
    }

    // 判断护甲脏污是否允许上传：未水合干净件禁止上传防抹除服务端数据，曾脏过或已水合件洗净后仍需上传空层
    public SoilLayer upload(Piece piece) {
        if (piece == null) return null;
        if (!piece.soil().isEmpty()) {
            // 一旦在本地变脏并准备上报，记入本地修改集合以支持后续洗净时同步空层
            locallyModified.add(piece.id());
            return piece.soil();
        }
        return hydratedIds.contains(piece.id()) || locallyModified.contains(piece.id()) ? piece.soil() : null;
    }

    // 每客户端 tick 刷新当前穿戴护甲绑定；单边模式下同步扫描背包、外部容器、光标与附近掉落物
    public void tick(Minecraft mc) {
        double radius;
        double maxDistSqr;
        boolean external;
        String id;
        String signature;
        ItemStack stack;
        ItemStack boots;
        ItemStack legs;
        AABB box;
        BlockPos dropPos;
        List<ItemEntity> nearby;
        List<PluginArmorMemory.SlotEntry> entries;
        List<PluginArmorMemory.WorldDropSnapshot> drops;
        List<PluginArmorMemory.OtherPlayerPos> others;

        if (mc.player == null || mc.level == null) return;
        equipped.clear();
        if (synced) {
            for (EquipmentSlot slot : Const.EQUIPPED_SLOTS) {
                stack = mc.player.getItemBySlot(slot);
                id = eligibleForSlot(stack, slot) ? serverId(stack) : "";
                if (!id.isEmpty()) equipped.put(stack, pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())));
            }
            return;
        }
        entries = new ArrayList<>();
        boots = mc.player.getItemBySlot(EquipmentSlot.FEET);
        legs = mc.player.getItemBySlot(EquipmentSlot.LEGS);
        if (eligibleForSlot(boots, EquipmentSlot.FEET)) add(entries, "feet", PluginArmorMemory.SlotKind.EQUIPPED_FEET, boots);
        if (eligibleForSlot(legs, EquipmentSlot.LEGS)) add(entries, "legs", PluginArmorMemory.SlotKind.EQUIPPED_LEGS, legs);
        for (int i = 0; i < mc.player.getInventory().getContainerSize(); i++) {
            stack = mc.player.getInventory().getItem(i);
            if (stack != boots && stack != legs) {
                add(entries, i < INV_KEYS.length ? INV_KEYS[i] : ("inventory/" + i), PluginArmorMemory.SlotKind.PLAYER_INVENTORY, stack);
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
        // 预计算搜索半径平方用于精确过滤包围盒角落的远距实体
        maxDistSqr = radius * radius;
        box = mc.player.getBoundingBox().inflate(radius);
        nearby = mc.level.getEntitiesOfClass(ItemEntity.class, box,
            drop -> drop.distanceToSqr(mc.player) <= maxDistSqr && eligible(drop.getItem()));
        drops = nearby.isEmpty() ? Collections.emptyList() : new ArrayList<>(nearby.size());
        for (ItemEntity drop : nearby) {
            signature = canonicalSignature(drop.getItem());
            if (signature == null) continue;
            dropPos = drop.blockPosition();
            // 右移换算掉落物所在区块坐标
            drops.add(new PluginArmorMemory.WorldDropSnapshot(
                drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(), dropPos.getX() >> 4, dropPos.getZ() >> 4
            ));
        }

        others = mc.level.players().size() <= 1 ? Collections.emptyList() : new ArrayList<>(mc.level.players().size() - 1);
        for (var p : mc.level.players()) {
            if (p != mc.player) others.add(new PluginArmorMemory.OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
        }
        pluginMemory.tick(
            entries, external, mc.player.containerMenu.containerId, drops, others,
            mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.level.getChunkSource()::hasChunk
        );
        bindBoots(boots, pluginMemory.equippedBoots());
        bindLegs(legs, pluginMemory.equippedLeggings());
    }

    // 复用包装后的单边靴子绑定对象，减少每 tick 重复创建 Piece 记录
    private void bindBoots(ItemStack stack, PluginArmorMemory.Piece p) {
        if (p == null) return;
        if (p != lastPluginBoots || cachedPluginBootsPiece == null) {
            lastPluginBoots = p;
            cachedPluginBootsPiece = new Piece("plugin/feet/" + System.identityHashCode(p), p.soil);
        }
        equipped.put(stack, cachedPluginBootsPiece);
    }

    // 复用包装后的单边护腿绑定对象，减少每 tick 重复创建 Piece 记录
    private void bindLegs(ItemStack stack, PluginArmorMemory.Piece p) {
        if (p == null) return;
        if (p != lastPluginLegs || cachedPluginLegsPiece == null) {
            lastPluginLegs = p;
            cachedPluginLegsPiece = new Piece("plugin/legs/" + System.identityHashCode(p), p.soil);
        }
        equipped.put(stack, cachedPluginLegsPiece);
    }

    // 若物品堆属于可沾灰护甲且签名有效，则加入槽位快照列表
    private static void add(List<PluginArmorMemory.SlotEntry> entries, String key, int slotKind, ItemStack stack) {
        String signature = canonicalSignature(stack);

        if (signature != null) entries.add(new PluginArmorMemory.SlotEntry(key, slotKind, signature));
    }

    // 按对象引用查找当前穿戴护甲的脏污绑定记录
    public Piece equipped(ItemStack stack) {
        return equipped.get(stack);
    }

    // 判断物品堆是否为靴子或护腿类型的护甲物品
    public static boolean eligible(ItemStack stack) {
        return stack != null
            && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && (armor.getEquipmentSlot() == EquipmentSlot.FEET || armor.getEquipmentSlot() == EquipmentSlot.LEGS);
    }

    // 判断物品堆是否严格匹配指定的穿戴槽位
    private static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return stack != null
            && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && armor.getEquipmentSlot() == slot;
    }

    // 从物品根 NBT 读取服务端分配的护甲唯一 ID
    public static String serverId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        return tag == null ? "" : tag.getString(Const.ARMOR_ID_KEY);
    }

    // 计算护甲规范签名：排除耐久与 dirtyshoe_id 并纳入 ForgeCaps，通过线程局部弱缓存避免重复序列化
    public static String canonicalSignature(ItemStack stack) {
        int keyCount = 0;
        int tagHash = 0;
        String sig;
        Item item;
        CompoundTag tag;
        Tag capabilities;
        CachedSignature cached;
        WeakHashMap<ItemStack, CachedSignature> cache;

        if (!eligible(stack)) return null;
        item = stack.getItem();
        tag = stack.getTag();
        if (tag != null) {
            for (String key : tag.getAllKeys()) {
                if (Const.DAMAGE_KEY.equals(key) || Const.ARMOR_ID_KEY.equals(key)) continue;
                keyCount++;
                // 累加排除易变字段后的键值哈希，用于快速校验弱缓存是否仍有效
                tagHash += key.hashCode() * 31 + Objects.hashCode(tag.get(key));
            }
        }
        cache = SIGNATURE_CACHE.get();
        cached = cache.get(stack);
        if (cached != null && cached.item() == item && cached.keyCount() == keyCount && cached.tagHash() == tagHash
                && (cached.tagRef() == tag || keyCount == 0)) {
            return cached.signature();
        }
        capabilities = stack.save(new CompoundTag()).get(Const.FORGE_CAPS_KEY);
        sig = AtomicFiles.sha256Hex(
            BuiltInRegistries.ITEM.getKey(item) + "\n" + canonicalRootTag(tag)
                + "\n" + (capabilities == null ? "" : canonicalTag(capabilities))
        );
        cache.put(stack, new CachedSignature(item, tag, keyCount, tagHash, sig));
        return sig;
    }

    // 对物品根 NBT 剔除 Damage 和 dirtyshoe_id 后按字典序稳定序列化
    private static String canonicalRootTag(CompoundTag compound) {
        List<String> keys;
        StringJoiner out;

        if (compound == null || compound.isEmpty()) return "{}";
        keys = new ArrayList<>(compound.size());
        for (String key : compound.getAllKeys()) {
            if (!Const.DAMAGE_KEY.equals(key) && !Const.ARMOR_ID_KEY.equals(key)) keys.add(key);
        }
        if (keys.isEmpty()) return "{}";
        Collections.sort(keys);
        out = new StringJoiner(",", "{", "}");
        for (String key : keys) out.add(StringTag.quoteAndEscape(key) + ":" + canonicalTag(compound.get(key)));
        return out.toString();
    }

    // 递归对复合 NBT 和列表 NBT 按字典序稳定序列化，消除键插入顺序差异
    private static String canonicalTag(Tag value) {
        List<String> keys;
        StringJoiner out;

        if (value instanceof CompoundTag compound) {
            if (compound.isEmpty()) return "{}";
            keys = new ArrayList<>(compound.getAllKeys());
            Collections.sort(keys);
            out = new StringJoiner(",", "{", "}");
            for (String key : keys) out.add(StringTag.quoteAndEscape(key) + ":" + canonicalTag(compound.get(key)));
            return out.toString();
        }
        if (value instanceof ListTag list) {
            out = new StringJoiner(",", "[", "]");
            for (Tag child : list) out.add(canonicalTag(child));
            return out.toString();
        }
        return value.toString();
    }
}
