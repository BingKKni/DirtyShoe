package io.github.bingkkni.dirtyshoe;

import com.google.gson.*;
import com.mojang.serialization.JsonOps;
import io.github.bingkkni.dirtyshoe.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import java.lang.ref.WeakReference;
import java.util.*;
import static io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;

/** Authoritative IDs and plugin-server memory are deliberately separate identity domains. */
public final class EquipmentTracker {
    public record Piece(String id, SoilLayer soil) {}
    private record SigKey(Item item, DataComponentPatch patch) {}
    private static final Map<CustomData, String> SERVER_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static WeakReference<HolderLookup.Provider> signatureRegistries = new WeakReference<>(null);
    private static final Map<SigKey, String> SIGNATURE_CACHE = new LinkedHashMap<>(128, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<SigKey, String> eldest) { return size() > 512; }
    };

    public final PluginArmorMemory pluginMemory = new PluginArmorMemory();
    private final Map<String, Piece> pieces = new HashMap<>();
    public final Set<String> hydratedIds = new HashSet<>();
    private final Set<String> locallyModified = new HashSet<>();
    private final IdentityHashMap<ItemStack, Piece> equipped = new IdentityHashMap<>();
    private boolean synced;

    public void serverMode() {
        if (!synced) { clear(); synced = true; }
    }
    public void clear() {
        pluginMemory.clearAll(); pieces.clear(); hydratedIds.clear(); locallyModified.clear(); equipped.clear();
    }
    public void hydrate(String id, SoilLayer soil) {
        if (id == null) return;
        pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())).soil().copyFrom(soil);
        hydratedIds.add(id);
    }
    public void markEquippedModified() { for (Piece p : equipped.values()) locallyModified.add(p.id()); }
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
            for (var slot : new EquipmentSlot[]{EquipmentSlot.FEET, EquipmentSlot.LEGS}) {
                ItemStack stack = mc.player.getItemBySlot(slot);
                String id = eligible(stack) ? serverId(stack) : "";
                if (!id.isEmpty()) equipped.put(stack, pieces.computeIfAbsent(id, k -> new Piece(k, new SoilLayer())));
            }
            return;
        }
        List<SlotEntry> entries = new ArrayList<>();
        var boots = mc.player.getItemBySlot(EquipmentSlot.FEET);
        var legs = mc.player.getItemBySlot(EquipmentSlot.LEGS);
        add(entries, "feet", SlotType.EQUIPPED_FEET, boots);
        add(entries, "legs", SlotType.EQUIPPED_LEGS, legs);
        var inv = mc.player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            var stack = inv.getItem(i);
            if (stack != boots && stack != legs) add(entries, "inventory/" + i, SlotType.PLAYER_INVENTORY, stack);
        }
        var menu = mc.player.containerMenu;
        boolean external = menu != mc.player.inventoryMenu;
        if (external) for (int i = 0; i < menu.slots.size(); i++) {
            var slot = menu.slots.get(i);
            if (slot.container != inv) add(entries, "external/" + menu.containerId + "/" + i, SlotType.EXTERNAL_CONTAINER, slot.getItem());
        }
        add(entries, "cursor", SlotType.CURSOR, menu.getCarried());
        double radius = pluginMemory.dropSearchRadius();
        double maxDistSqr = radius * radius;
        List<WorldDropSnapshot> drops = new ArrayList<>();
        for (ItemEntity drop : mc.level.getEntitiesOfClass(ItemEntity.class, mc.player.getBoundingBox().inflate(radius))) {
            if (drop.distanceToSqr(mc.player) > maxDistSqr) continue;
            String signature = canonicalSignature(drop.getItem());
            if (signature == null) continue;
            int x = drop.blockPosition().getX() >> 4, z = drop.blockPosition().getZ() >> 4;
            drops.add(new WorldDropSnapshot(drop.getId(), signature, drop.getX(), drop.getY(), drop.getZ(), x, z));
        }
        List<OtherPlayerPos> others = new ArrayList<>();
        for (var p : mc.level.players()) if (p != mc.player) others.add(new OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
        var chunkSource = mc.level.getChunkSource();
        pluginMemory.tick(entries, external, menu.containerId, drops, others, mc.player.getX(), mc.player.getY(), mc.player.getZ(), chunkSource::hasChunk);
        bind(boots, pluginMemory.equippedBoots(), "feet"); bind(legs, pluginMemory.equippedLeggings(), "legs");
    }
    private void bind(ItemStack stack, PluginArmorMemory.Piece p, String slot) {
        if (p != null) equipped.put(stack, new Piece("plugin/" + slot + "/" + System.identityHashCode(p), p.soil));
    }
    private static void add(List<SlotEntry> entries, String key, SlotType type, ItemStack stack) {
        String signature = canonicalSignature(stack);
        if (signature != null) entries.add(new SlotEntry(key, type, signature));
    }
    public Piece equipped(ItemStack stack) { return equipped.get(stack); }
    public static boolean eligible(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        var eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }
    public static String serverId(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return "";
        return SERVER_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr("dirtyshoe_id", ""));
    }
    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        var level = Minecraft.getInstance().level;
        return level == null ? null : canonicalSignature(stack, level.registryAccess());
    }
    public static String canonicalSignature(ItemStack stack, HolderLookup.Provider registries) {
        if (!eligible(stack) || registries == null) return null;
        SigKey key = new SigKey(stack.getItem(), stack.getComponentsPatch());
        synchronized (SIGNATURE_CACHE) {
            if (signatureRegistries.get() != registries) {
                SIGNATURE_CACHE.clear();
                signatureRegistries = new WeakReference<>(registries);
            } else {
                String cached = SIGNATURE_CACHE.get(key);
                if (cached != null) return cached;
            }
        }
        String computed = computeCanonicalSignature(stack, registries);
        if (computed != null) {
            synchronized (SIGNATURE_CACHE) {
                if (signatureRegistries.get() == registries) {
                    SIGNATURE_CACHE.put(key, computed);
                }
            }
        }
        return computed;
    }
    private static String computeCanonicalSignature(ItemStack stack, HolderLookup.Provider registries) {
        var copy = stack.copy(); copy.remove(DataComponents.DAMAGE);
        var data = copy.get(DataComponents.CUSTOM_DATA);
        if (data != null) {
            var tag = data.copyTag(); tag.remove("dirtyshoe_id");
            if (tag.isEmpty()) copy.remove(DataComponents.CUSTOM_DATA);
            else copy.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
        try {
            var ops = registries.createSerializationContext(JsonOps.INSTANCE);
            JsonElement json = DataComponentMap.CODEC.encodeStart(ops, copy.getComponents()).getOrThrow();
            return AtomicFiles.sha256Hex(BuiltInRegistries.ITEM.getKey(copy.getItem()) + "\n" + canonicalJson(json));
        } catch (RuntimeException ex) {
            // Never merge equipment on an incomplete/lossy signature.
            DirtyShoeClient.LOG.debug("Cannot fingerprint equipment", ex); return null;
        }
    }
    private static String canonicalJson(JsonElement value) {
        if (value.isJsonObject()) {
            List<String> keys = new ArrayList<>(value.getAsJsonObject().keySet()); Collections.sort(keys);
            StringJoiner out = new StringJoiner(",", "{", "}");
            for (String key : keys) out.add(new JsonPrimitive(key) + ":" + canonicalJson(value.getAsJsonObject().get(key)));
            return out.toString();
        }
        if (value.isJsonArray()) {
            StringJoiner out = new StringJoiner(",", "[", "]");
            for (JsonElement child : value.getAsJsonArray()) out.add(canonicalJson(child));
            return out.toString();
        }
        return value.toString();
    }
}
