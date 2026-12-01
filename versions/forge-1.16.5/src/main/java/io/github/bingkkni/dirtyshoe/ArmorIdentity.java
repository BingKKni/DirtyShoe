package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.AtomicFiles;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import java.util.*;
import net.minecraft.inventory.EquipmentSlotType;

/** Vanilla NBT only; this class is safe to load on a dedicated server. */
public final class ArmorIdentity {
    private ArmorIdentity() {}
    public static boolean eligible(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof ArmorItem && (((ArmorItem) stack.getItem()).getSlot() == EquipmentSlotType.FEET || ((ArmorItem) stack.getItem()).getSlot() == EquipmentSlotType.LEGS);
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
        id = UUID.randomUUID().toString(); seen.add(id);
        stack.getOrCreateTag().putString("dirtyshoe_id", id);
    }
    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        CompoundNBT tag = stack.getTag() == null ? new CompoundNBT() : (CompoundNBT) stack.getTag().copy();
        tag.remove("Damage"); tag.remove("dirtyshoe_id");
        return AtomicFiles.sha256Hex(String.valueOf(stack.getItem().getRegistryName()) + ":" + canonical(tag));
    }
    private static String canonical(INBT value) {
        if (value instanceof CompoundNBT) {
            CompoundNBT tag = (CompoundNBT) value;
            StringBuilder out = new StringBuilder("{");
            for (String key : new TreeSet<String>(tag.getAllKeys())) {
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
