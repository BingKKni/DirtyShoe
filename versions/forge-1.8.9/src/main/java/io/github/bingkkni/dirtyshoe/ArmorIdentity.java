package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.AtomicFiles;
import net.minecraft.item.*;
import net.minecraft.nbt.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Vanilla NBT only; this class is safe to load on a dedicated server. */
public final class ArmorIdentity {
    private static final ConcurrentHashMap<Item, String> UNTAGGED_CACHE = new ConcurrentHashMap<Item, String>();
    private static final ThreadLocal<WeakHashMap<ItemStack, CachedSig>> STACK_CACHE = new ThreadLocal<WeakHashMap<ItemStack, CachedSig>>() {
        @Override protected WeakHashMap<ItemStack, CachedSig> initialValue() {
            return new WeakHashMap<ItemStack, CachedSig>();
        }
    };

    private static final class CachedSig {
        final Item item;
        final NBTTagCompound tag;
        final int tagHash;
        final String signature;
        CachedSig(Item item, NBTTagCompound tag, int tagHash, String signature) {
            this.item = item;
            this.tag = tag;
            this.tagHash = tagHash;
            this.signature = signature;
        }
    }

    private ArmorIdentity() {}

    public static boolean eligible(ItemStack stack) {
        if (stack == null) return false;
        Item item = stack.getItem();
        if (!(item instanceof ItemArmor)) return false;
        int type = ((ItemArmor) item).armorType;
        return type == 2 || type == 3;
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
        NBTTagCompound tag = stack.getTagCompound();
        if (tag == null || hasOnlyTransientKeys(tag)) {
            String sig = UNTAGGED_CACHE.get(item);
            if (sig == null) {
                sig = AtomicFiles.sha256Hex(String.valueOf(Item.itemRegistry.getNameForObject(item)) + ":{}");
                UNTAGGED_CACHE.put(item, sig);
            }
            return sig;
        }
        int hash = effectiveTagHash(tag);
        WeakHashMap<ItemStack, CachedSig> cache = STACK_CACHE.get();
        CachedSig cached = cache.get(stack);
        if (cached != null && cached.item == item && cached.tag == tag && cached.tagHash == hash) {
            return cached.signature;
        }
        String sig = AtomicFiles.sha256Hex(String.valueOf(Item.itemRegistry.getNameForObject(item)) + ":" + canonical(tag));
        cache.put(stack, new CachedSig(item, tag, hash, sig));
        return sig;
    }

    private static boolean isIgnoredRootKey(String key) {
        return "Damage".equals(key) || "dirtyshoe_id".equals(key);
    }

    private static boolean hasOnlyTransientKeys(NBTTagCompound tag) {
        Set<String> keys = tag.getKeySet();
        if (keys.isEmpty()) return true;
        if (keys.size() > 2) return false;
        for (String key : keys) {
            if (!isIgnoredRootKey(key)) return false;
        }
        return true;
    }

    private static int effectiveTagHash(NBTTagCompound tag) {
        int h = 0;
        for (String key : tag.getKeySet()) {
            if (isIgnoredRootKey(key)) continue;
            NBTBase val = tag.getTag(key);
            h += key.hashCode() * 31 + (val == null ? 0 : val.hashCode());
        }
        return h;
    }

    private static String canonical(NBTBase value) {
        if (value == null) return "null";
        StringBuilder out = new StringBuilder(64);
        appendCanonical(out, value, true);
        return out.toString();
    }

    private static void appendCanonical(StringBuilder out, NBTBase value, boolean root) {
        if (value instanceof NBTTagCompound) {
            NBTTagCompound tag = (NBTTagCompound) value;
            out.append('{');
            Set<String> rawKeys = tag.getKeySet();
            if (!rawKeys.isEmpty()) {
                List<String> keys = new ArrayList<String>(rawKeys.size());
                for (String key : rawKeys) {
                    if (root && isIgnoredRootKey(key)) continue;
                    keys.add(key);
                }
                if (keys.size() > 1) Collections.sort(keys);
                for (int i = 0, size = keys.size(); i < size; i++) {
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
            for (int i = 0, count = list.tagCount(); i < count; i++) {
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
