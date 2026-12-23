package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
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
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;

/** Authoritative IDs and plugin-server memory are deliberately separate identity domains. */
public final class EquipmentTracker {
    public record Piece(String id, SoilLayer soil) {}

    private static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS};
    private static final String[] INV_KEYS = new String[64];
    static {
        for (int i = 0; i < INV_KEYS.length; i++) INV_KEYS[i] = "inventory/" + i;
    }

    private static final class CachedSignature {
        final Item item;
        final CompoundTag tagRef;
        final int keyCount;
        final int tagHash;
        final String signature;
        CachedSignature(Item item, CompoundTag tagRef, int keyCount, int tagHash, String signature) {
            this.item = item;
            this.tagRef = tagRef;
            this.keyCount = keyCount;
            this.tagHash = tagHash;
            this.signature = signature;
        }
    }

    private static final ThreadLocal<WeakHashMap<ItemStack, CachedSignature>> SIGNATURE_CACHE =
        ThreadLocal.withInitial(WeakHashMap::new);

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    private final Map<String, Piece> pieces = new HashMap<>();
    public final Set<String> hydratedIds = new HashSet<>();
    private final Set<String> locallyModified = new HashSet<>();
    private final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private PluginArmorMemory.Piece lastPluginBoots, lastPluginLegs;
    private Piece cachedPluginBootsPiece, cachedPluginLegsPiece;
    private boolean synced;

    public void serverMode() {
        if (!synced) {
            clear();
            synced = true;
        }
    }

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

    public void hydrate(String id, SoilLayer soil) {
        if (id == null) return;
        pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())).soil().copyFrom(soil);
        hydratedIds.add(id);
    }

    public void markEquippedModified() {
        for (Piece p : equipped.values()) locallyModified.add(p.id());
    }

    public SoilLayer upload(Piece p) {
        if (p == null) return null;
        if (!p.soil().isEmpty()) {
            locallyModified.add(p.id());
            return p.soil();
        }
        return hydratedIds.contains(p.id()) || locallyModified.contains(p.id()) ? p.soil() : null;
    }

    public void tick(Minecraft mc) {
        if (mc.player == null || mc.level == null) return;
        equipped.clear();
        if (synced) {
            for (EquipmentSlot slot : EQUIPPED_SLOTS) {
                ItemStack stack = mc.player.getItemBySlot(slot);
                String id = eligibleForSlot(stack, slot) ? serverId(stack) : "";
                if (!id.isEmpty()) equipped.put(stack, pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())));
            }
            return;
        }
        List<SlotEntry> entries = new ArrayList<>();
        var boots = mc.player.getItemBySlot(EquipmentSlot.FEET);
        var legs = mc.player.getItemBySlot(EquipmentSlot.LEGS);
        if (eligibleForSlot(boots, EquipmentSlot.FEET)) add(entries, "feet", SlotType.EQUIPPED_FEET, boots);
        if (eligibleForSlot(legs, EquipmentSlot.LEGS)) add(entries, "legs", SlotType.EQUIPPED_LEGS, legs);
        var inv = mc.player.getInventory();
        int invSize = inv.getContainerSize();
        for (int i = 0; i < invSize; i++) {
            var stack = inv.getItem(i);
            if (stack != boots && stack != legs) {
                add(entries, i < INV_KEYS.length ? INV_KEYS[i] : ("inventory/" + i), SlotType.PLAYER_INVENTORY, stack);
            }
        }
        var menu = mc.player.containerMenu;
        boolean external = menu != mc.player.inventoryMenu;
        if (external) {
            for (int i = 0; i < menu.slots.size(); i++) {
                var slot = menu.slots.get(i);
                if (slot.container != inv) add(entries, "external/" + menu.containerId + "/" + i, SlotType.EXTERNAL_CONTAINER, slot.getItem());
            }
        }
        add(entries, "cursor", SlotType.CURSOR, menu.getCarried());

        double radius = pluginMemory.dropSearchRadius();
        double maxDistSqr = radius * radius;
        AABB box = mc.player.getBoundingBox().inflate(radius);
        List<ItemEntity> nearby = mc.level.getEntitiesOfClass(ItemEntity.class, box,
            drop -> drop.distanceToSqr(mc.player) <= maxDistSqr && eligible(drop.getItem()));
        List<WorldDropSnapshot> drops = nearby.isEmpty() ? Collections.emptyList() : new ArrayList<>(nearby.size());
        for (ItemEntity drop : nearby) {
            String signature = canonicalSignature(drop.getItem());
            if (signature == null) continue;
            BlockPos dpos = drop.blockPosition();
            drops.add(new WorldDropSnapshot(drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(), dpos.getX() >> 4, dpos.getZ() >> 4));
        }

        var levelPlayers = mc.level.players();
        List<OtherPlayerPos> others = levelPlayers.size() <= 1 ? Collections.emptyList() : new ArrayList<>(levelPlayers.size() - 1);
        for (var p : levelPlayers) {
            if (p != mc.player) others.add(new OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
        }
        var chunkSource = mc.level.getChunkSource();
        pluginMemory.tick(entries, external, menu.containerId, drops, others,
            mc.player.getX(), mc.player.getY(), mc.player.getZ(), chunkSource::hasChunk);
        bindBoots(boots, pluginMemory.equippedBoots());
        bindLegs(legs, pluginMemory.equippedLeggings());
    }

    private void bindBoots(ItemStack stack, PluginArmorMemory.Piece p) {
        if (p == null) return;
        if (p != lastPluginBoots || cachedPluginBootsPiece == null) {
            lastPluginBoots = p;
            cachedPluginBootsPiece = new Piece("plugin/feet/" + System.identityHashCode(p), p.soil);
        }
        equipped.put(stack, cachedPluginBootsPiece);
    }

    private void bindLegs(ItemStack stack, PluginArmorMemory.Piece p) {
        if (p == null) return;
        if (p != lastPluginLegs || cachedPluginLegsPiece == null) {
            lastPluginLegs = p;
            cachedPluginLegsPiece = new Piece("plugin/legs/" + System.identityHashCode(p), p.soil);
        }
        equipped.put(stack, cachedPluginLegsPiece);
    }

    private static void add(List<SlotEntry> entries, String key, SlotType type, ItemStack stack) {
        String signature = canonicalSignature(stack);
        if (signature != null) entries.add(new SlotEntry(key, type, signature));
    }

    public Piece equipped(ItemStack stack) { return equipped.get(stack); }

    public static boolean eligible(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.getItem() instanceof ArmorItem armor
            && (armor.getEquipmentSlot() == EquipmentSlot.FEET || armor.getEquipmentSlot() == EquipmentSlot.LEGS);
    }

    private static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && armor.getEquipmentSlot() == slot;
    }

    public static String serverId(ItemStack stack) {
        var tag = stack.getTag();
        return tag == null ? "" : tag.getString("dirtyshoe_id");
    }

    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        Item item = stack.getItem();
        CompoundTag tag = stack.getTag();
        int keyCount = 0;
        int tagHash = 0;
        if (tag != null) {
            for (String key : tag.getAllKeys()) {
                if ("Damage".equals(key) || "dirtyshoe_id".equals(key)) continue;
                keyCount++;
                tagHash += key.hashCode() * 31 + Objects.hashCode(tag.get(key));
            }
        }
        WeakHashMap<ItemStack, CachedSignature> cache = SIGNATURE_CACHE.get();
        CachedSignature cached = cache.get(stack);
        if (cached != null && cached.item == item && cached.keyCount == keyCount && cached.tagHash == tagHash
                && (cached.tagRef == tag || keyCount == 0)) {
            return cached.signature;
        }
        CompoundTag serialized = stack.save(new CompoundTag());
        Tag capabilities = serialized.get("ForgeCaps");
        String sig = AtomicFiles.sha256Hex(BuiltInRegistries.ITEM.getKey(item) + "\n" + canonicalRootTag(tag)
            + "\n" + (capabilities == null ? "" : canonicalTag(capabilities)));
        cache.put(stack, new CachedSignature(item, tag, keyCount, tagHash, sig));
        return sig;
    }

    private static String canonicalRootTag(CompoundTag compound) {
        if (compound == null || compound.isEmpty()) return "{}";
        List<String> keys = new ArrayList<>(compound.size());
        for (String key : compound.getAllKeys()) {
            if (!"Damage".equals(key) && !"dirtyshoe_id".equals(key)) keys.add(key);
        }
        if (keys.isEmpty()) return "{}";
        Collections.sort(keys);
        StringJoiner out = new StringJoiner(",", "{", "}");
        for (String key : keys) {
            out.add(StringTag.quoteAndEscape(key) + ":" + canonicalTag(compound.get(key)));
        }
        return out.toString();
    }

    private static String canonicalTag(Tag value) {
        if (value instanceof CompoundTag compound) {
            if (compound.isEmpty()) return "{}";
            List<String> keys = new ArrayList<>(compound.getAllKeys());
            Collections.sort(keys);
            StringJoiner out = new StringJoiner(",", "{", "}");
            for (String key : keys) {
                out.add(StringTag.quoteAndEscape(key) + ":" + canonicalTag(compound.get(key)));
            }
            return out.toString();
        }
        if (value instanceof ListTag list) {
            StringJoiner out = new StringJoiner(",", "[", "]");
            for (Tag child : list) out.add(canonicalTag(child));
            return out.toString();
        }
        return value.toString();
    }
}
