package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.AtomicFiles;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import java.util.*;
import net.minecraft.inventory.EntityEquipmentSlot;

/** Vanilla NBT only; this class is safe to load on a dedicated server. */
public final class ArmorIdentity {
    private ArmorIdentity() {}
    public static boolean eligible(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getItem() instanceof ItemArmor && (((ItemArmor) stack.getItem()).armorType == EntityEquipmentSlot.FEET || ((ItemArmor) stack.getItem()).armorType == EntityEquipmentSlot.LEGS);
    }
    public static String id(ItemStack stack) {
        if (!eligible(stack)) return null;
        NBTTagCompound tag = stack.getTagCompound();
        String id = tag == null ? "" : tag.getString("dirtyshoe_id");
        return id.isEmpty() ? null : id;
    }
    public static void ensureId(ItemStack stack, Set<String> seen) {
        if (!eligible(stack)) return;
        String id = id(stack);
        if (id != null && seen.add(id)) return;
        id = UUID.randomUUID().toString(); seen.add(id);
        if (!stack.hasTagCompound()) stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("dirtyshoe_id", id);
    }
    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        NBTTagCompound tag = stack.getTagCompound() == null ? new NBTTagCompound() : (NBTTagCompound) stack.getTagCompound().copy();
        tag.removeTag("Damage"); tag.removeTag("dirtyshoe_id");
        return AtomicFiles.sha256Hex(String.valueOf(stack.getItem().getRegistryName()) + ":" + canonical(tag));
    }
    private static String canonical(NBTBase value) {
        if (value instanceof NBTTagCompound) {
            NBTTagCompound tag = (NBTTagCompound) value;
            StringBuilder out = new StringBuilder("{");
            for (String key : new TreeSet<String>(tag.getKeySet())) {
                // Length prefixes avoid key/value delimiter ambiguity.
                out.append(key.length()).append(':').append(key).append('=').append(canonical(tag.getTag(key))).append(';');
            }
            return out.append('}').toString();
        }
        if (value instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) value;
            StringBuilder out = new StringBuilder("[");
            for (int i = 0; i < list.tagCount(); i++) out.append(canonical(list.get(i))).append(';');
            return out.append(']').toString();
        }
        if (value instanceof NBTTagByteArray) return "bytes:" + Arrays.toString(((NBTTagByteArray) value).getByteArray());
        if (value instanceof NBTTagIntArray) return "ints:" + Arrays.toString(((NBTTagIntArray) value).getIntArray());
        return value == null ? "null" : value.toString();
    }
}
