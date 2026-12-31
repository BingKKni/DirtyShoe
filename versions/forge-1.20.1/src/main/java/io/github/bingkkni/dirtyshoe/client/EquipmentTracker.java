package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.session.PluginArmorMemory;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// Forge 1.20.1 客户端护甲追踪器：双端模式按服务端 NBT ID 绑定，单边模式按规范 NBT + ForgeCaps 指纹追踪
public final class EquipmentTracker extends EquipmentCache {
    // 护甲 NBT 键名与追踪槽位常量
    public static final class Const {
        private static final String TAG_KEY = "tag"; // 物品存档中的根标签键名
        public static final String DAMAGE_KEY = "Damage"; // 计算规范指纹时需排除的耐久损耗 NBT 键名
        public static final String FORGE_CAPS_KEY = "ForgeCaps"; // 纳入规范指纹的 Forge 能力数据键名
        public static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与追踪的脚部与腿部槽位

        private static final String[] INV_KEYS = buildInventoryKeys(); // 常用背包槽位键查表

        private Const() {}
    }

    // 单件装备的规范标签与能力快照，不能引用物品或能力提供者的可变数据
    private record CachedSignature(Item item, CompoundTag tag, Tag capabilities, String signature) {}

    private static final ThreadLocal<WeakHashMap<ItemStack, CachedSignature>> SIGNATURE_CACHE =
        ThreadLocal.withInitial(WeakHashMap::new); // 按线程复用物品签名缓存

    private PluginArmorMemory.Piece lastPluginBoots;
    private PluginArmorMemory.Piece lastPluginLegs;
    private Piece cachedPluginBootsPiece;
    private Piece cachedPluginLegsPiece;

    // 预生成常用背包槽位键字符串表，避免每 tick 反复拼接字符串产生临时对象
    private static String[] buildInventoryKeys() {
        String[] keys = new String[64];

        for (int i = 0; i < keys.length; i++) keys[i] = "inventory/" + i;
        return keys;
    }

    // 同步释放本版本缓存的插件护甲包装对象
    @Override
    public void clear() {
        super.clear();
        lastPluginBoots = null;
        lastPluginLegs = null;
        cachedPluginBootsPiece = null;
        cachedPluginLegsPiece = null;
    }

    // 每客户端 tick 刷新当前穿戴护甲绑定；单边模式下同步扫描背包、外部容器、光标与附近掉落物
    public void tick(Minecraft mc) {
        boolean external;
        String id;
        ItemStack stack;
        ItemStack boots;
        ItemStack legs;
        List<PluginArmorMemory.SlotEntry> entries;
        List<PluginArmorMemory.OtherPlayerPos> others;

        if (mc.player == null || mc.level == null) return;
        equipped.clear();
        if (synced) {
            for (EquipmentSlot slot : Const.EQUIPPED_SLOTS) {
                stack = mc.player.getItemBySlot(slot);
                id = eligibleForSlot(stack, slot) ? serverId(stack) : "";
                if (!id.isEmpty()) equipped.put(stack, piece(id));
            }
            trim();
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
                add(entries, i < Const.INV_KEYS.length ? Const.INV_KEYS[i] : ("inventory/" + i), PluginArmorMemory.SlotKind.PLAYER_INVENTORY, stack);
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

        others = mc.level.players().size() <= 1 ? Collections.emptyList() : new ArrayList<>(mc.level.players().size() - 1);
        for (var p : mc.level.players()) {
            if (p != mc.player) others.add(new PluginArmorMemory.OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
        }
        pluginMemory.tick(
            entries, external, mc.player.containerMenu.containerId, drops(mc, entries), others,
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

    // 适配本版本的字符串标签读取接口
    static String stringValue(CompoundTag tag, String key) {
        return tag.getString(key);
    }

    // 从物品根 NBT 读取服务端分配的护甲唯一 ID
    public static String serverId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        return tag == null ? "" : ArmorTags.read(tag);
    }

    // 比较同一时刻的有效护甲标签与能力数据，仅在内容变化时重新编码指纹
    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        return boundSignature(stack, stack.getItem());
    }

    // 结合指定物品身份与物品栈当前标签计算规范指纹，兼容原栈取空后的标签比对
    public static String boundSignature(ItemStack stack, Item item) {
        String signature;
        CompoundTag saved;
        CompoundTag tag;
        Tag capabilities;
        CachedSignature cached;
        WeakHashMap<ItemStack, CachedSignature> cache;

        if (stack == null || item == null) return null;
        // ForgeCaps 可在根标签不变时独立增删或修改，必须在查询缓存前重新读取
        saved = stack.save(new CompoundTag());
        tag = saved.getCompound(Const.TAG_KEY);
        // 原版保存时已深拷贝物品标签，去除耐久与服务端标识不会改动物品本身
        tag.remove(Const.DAMAGE_KEY);
        ArmorTags.strip(tag);
        if (tag.isEmpty()) saved.remove(Const.TAG_KEY);
        capabilities = saved.get(Const.FORGE_CAPS_KEY);
        cache = SIGNATURE_CACHE.get();
        cached = cache.get(stack);
        if (cached != null && cached.item() == item && cached.tag().equals(tag)
                && Objects.equals(cached.capabilities(), capabilities)) return cached.signature();
        // 沿用存档中的规范格式，使用绑定物品身份与当前规范标签计算指纹
        signature = AtomicFiles.sha256Hex(BuiltInRegistries.ITEM.getKey(item) + "\n" + canonicalTag(tag)
            + "\n" + (capabilities == null ? "" : canonicalTag(capabilities)));
        // 模组能力提供者可能反复返回同一份可变标签，缓存时必须单独拷贝
        cache.put(stack, new CachedSignature(item, tag, capabilities == null ? null : capabilities.copy(), signature));
        return signature;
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
