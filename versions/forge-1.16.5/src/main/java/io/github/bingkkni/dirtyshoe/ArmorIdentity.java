package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.AtomicFiles;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.item.ArmorItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.*;

/** Vanilla NBT only; this class is safe to load on a dedicated server. */
public final class ArmorIdentity {
    private static final ConcurrentHashMap<Item, String> PLAIN_ITEM_SIGS = new ConcurrentHashMap<Item, String>();
    private static final Map<ItemStack, CachedSig> STACK_SIGS = Collections.synchronizedMap(new WeakHashMap<ItemStack, CachedSig>());

    private static final class CachedSig {
        final Item item;
        final CompoundNBT tagRef;
        final int nonIgnoredHash;
        final String signature;
        CachedSig(Item item, CompoundNBT tagRef, int nonIgnoredHash, String signature) {
            this.item = item;
            this.tagRef = tagRef;
            this.nonIgnoredHash = nonIgnoredHash;
            this.signature = signature;
        }
    }

    private ArmorIdentity() {}

    public static boolean eligible(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (!(item instanceof ArmorItem)) return false;
        EquipmentSlotType slot = ((ArmorItem) item).getSlot();
        return slot == EquipmentSlotType.FEET || slot == EquipmentSlotType.LEGS;
    }

    public static String id(ItemStack stack) {
        if (!eligible(stack)) return null;
        CompoundNBT tag = stack.getTag();
        String id = tag == null ? "" : tag.getString("dirtyshoe_id");
        return id.isEmpty() ? null : id;
    }

    public static void ensureId(ItemStack stack, Set<String> seen) {
        if (!eligible(stack)) return;
        String id = id(stack);
        if (id != null && seen.add(id)) return;
        id = UUID.randomUUID().toString();
        seen.add(id);
        stack.getOrCreateTag().putString("dirtyshoe_id", id);
    }

    private static boolean hasExtraKeys(CompoundNBT tag) {
        if (tag == null || tag.isEmpty()) return false;
        int size = tag.size();
        if (size > 2) return true;
        int ignored = (tag.contains("Damage") ? 1 : 0) + (tag.contains("dirtyshoe_id") ? 1 : 0);
        return size > ignored;
    }

    private static int computeNonIgnoredHash(CompoundNBT tag) {
        int h = 1;
        for (String key : tag.getAllKeys()) {
            if ("Damage".equals(key) || "dirtyshoe_id".equals(key)) continue;
            INBT val = tag.get(key);
            h += key.hashCode() * 31 + (val == null ? 0 : val.hashCode());
        }
        return h;
    }

    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        Item item = stack.getItem();
        CompoundNBT tag = stack.getTag();
        if (!hasExtraKeys(tag)) {
            String plain = PLAIN_ITEM_SIGS.get(item);
            if (plain == null) {
                plain = AtomicFiles.sha256Hex(String.valueOf(item.getRegistryName()) + ":{}");
                PLAIN_ITEM_SIGS.put(item, plain);
            }
            return plain;
        }
        int hash = computeNonIgnoredHash(tag);
        CachedSig cached = STACK_SIGS.get(stack);
        if (cached != null && cached.item == item && cached.tagRef == tag && cached.nonIgnoredHash == hash) {
            return cached.signature;
        }
        String sig = AtomicFiles.sha256Hex(String.valueOf(item.getRegistryName()) + ":" + canonicalRoot(tag));
        STACK_SIGS.put(stack, new CachedSig(item, tag, hash, sig));
        return sig;
    }

    private static String canonicalRoot(CompoundNBT tag) {
        if (tag == null || tag.isEmpty()) return "{}";
        List<String> keys = new ArrayList<String>(tag.size());
        for (String key : tag.getAllKeys()) {
            if (!"Damage".equals(key) && !"dirtyshoe_id".equals(key)) keys.add(key);
        }
        if (keys.isEmpty()) return "{}";
        if (keys.size() > 1) Collections.sort(keys);
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < keys.size(); i++) {
            String key = keys.get(i);
            out.append(key.length()).append(':').append(key).append('=').append(canonical(tag.get(key))).append(';');
        }
        return out.append('}').toString();
    }

    private static String canonical(INBT value) {
        if (value instanceof CompoundNBT) {
            CompoundNBT tag = (CompoundNBT) value;
            if (tag.isEmpty()) return "{}";
            List<String> keys = new ArrayList<String>(tag.getAllKeys());
            if (keys.size() > 1) Collections.sort(keys);
            StringBuilder out = new StringBuilder("{");
            for (int i = 0; i < keys.size(); i++) {
                String key = keys.get(i);
                // Length prefixes avoid key/value delimiter ambiguity.
                out.append(key.length()).append(':').append(key).append('=').append(canonical(tag.get(key))).append(';');
            }
            return out.append('}').toString();
        }
        if (value instanceof ListNBT) {
            ListNBT list = (ListNBT) value;
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < list.size(); i++) out.append(canonical(list.get(i))).append(';');
            return out.append(']').toString();
        }
        if (value instanceof ByteArrayNBT) return "bytes:" + Arrays.toString(((ByteArrayNBT) value).getAsByteArray());
        if (value instanceof IntArrayNBT) return "ints:" + Arrays.toString(((IntArrayNBT) value).getAsIntArray());
        if (value instanceof LongArrayNBT) return "longs:" + Arrays.toString(((LongArrayNBT) value).getAsLongArray());
        return value == null ? "null" : value.toString();
    }
}
