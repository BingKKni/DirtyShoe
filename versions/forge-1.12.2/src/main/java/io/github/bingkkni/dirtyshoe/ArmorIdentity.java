package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.AtomicFiles;
import java.util.*;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.*;
import net.minecraft.nbt.*;

/** Vanilla NBT only; this class is safe to load on a dedicated server. */
public final class ArmorIdentity {
    private static final class CachedSig {
        final Item item;
        final int meta;
        final NBTTagCompound tag;
        final int tagHash;
        final String signature;
        CachedSig(Item item, int meta, NBTTagCompound tag, int tagHash, String signature) {
            this.item = item;
            this.meta = meta;
            this.tag = tag;
            this.tagHash = tagHash;
            this.signature = signature;
        }
    }

    private static final ThreadLocal<WeakHashMap<ItemStack, CachedSig>> SIG_CACHE = new ThreadLocal<WeakHashMap<ItemStack, CachedSig>>() {
        @Override
        protected WeakHashMap<ItemStack, CachedSig> initialValue() {
            return new WeakHashMap<ItemStack, CachedSig>();
        }
    };

    private ArmorIdentity() {}

    public static boolean eligible(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        if (!(item instanceof ItemArmor)) return false;
        EntityEquipmentSlot type = ((ItemArmor) item).armorType;
        return type == EntityEquipmentSlot.FEET || type == EntityEquipmentSlot.LEGS;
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
        id = UUID.randomUUID().toString();
        seen.add(id);
        if (!stack.hasTagCompound()) stack.setTagCompound(new NBTTagCompound());
        stack.getTagCompound().setString("dirtyshoe_id", id);
    }

    public static String canonicalSignature(ItemStack stack) {
        if (!eligible(stack)) return null;
        Item item = stack.getItem();
        boolean damageable = stack.isItemStackDamageable();
        int meta = damageable ? 0 : stack.getMetadata();
        NBTTagCompound tag = stack.getTagCompound();
        int tagHash = tag == null ? 0 : tag.hashCode();
        WeakHashMap<ItemStack, CachedSig> cache = SIG_CACHE.get();
        CachedSig cached = cache.get(stack);
        if (cached != null && cached.item == item && cached.meta == meta && cached.tag == tag && cached.tagHash == tagHash) {
            return cached.signature;
        }
        StringBuilder raw = new StringBuilder(64);
        raw.append(item.getRegistryName());
        if (!damageable) {
            raw.append('@').append(meta);
        }
        raw.append(':');
        if (tag == null) {
            raw.append("{}");
        } else {
            appendCanonical(raw, tag, true);
        }
        String sig = AtomicFiles.sha256Hex(raw.toString());
        cache.put(stack, new CachedSig(item, meta, tag, tagHash, sig));
        return sig;
    }

    private static String canonical(NBTBase value) {
        if (value == null) return "null";
        StringBuilder out = new StringBuilder(64);
        appendCanonical(out, value, false);
        return out.toString();
    }

    private static void appendCanonical(StringBuilder out, NBTBase value, boolean skipRootTransient) {
        if (value instanceof NBTTagCompound) {
            NBTTagCompound tag = (NBTTagCompound) value;
            out.append('{');
            Set<String> keySet = tag.getKeySet();
            if (!keySet.isEmpty()) {
                List<String> keys = new ArrayList<String>(keySet.size());
                for (String key : keySet) {
                    if (skipRootTransient && ("Damage".equals(key) || "dirtyshoe_id".equals(key))) continue;
                    keys.add(key);
                }
                if (keys.size() > 1) Collections.sort(keys);
                for (int i = 0, n = keys.size(); i < n; i++) {
                    String key = keys.get(i);
                    // Length prefixes avoid key/value delimiter ambiguity.
                    out.append(key.length()).append(':').append(key).append('=');
                    appendCanonical(out, tag.getTag(key), false);
                    out.append(';');
                }
            }
            out.append('}');
            return;
        }
        if (value instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) value;
            out.append('[');
            for (int i = 0, n = list.tagCount(); i < n; i++) {
                appendCanonical(out, list.get(i), false);
                out.append(';');
            }
            out.append(']');
            return;
        }
        if (value instanceof NBTTagByteArray) {
            out.append("bytes:").append(Arrays.toString(((NBTTagByteArray) value).getByteArray()));
            return;
        }
        if (value instanceof NBTTagIntArray) {
            out.append("ints:").append(Arrays.toString(((NBTTagIntArray) value).getIntArray()));
            return;
        }
        out.append(value == null ? "null" : value.toString());
    }
}
