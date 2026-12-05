package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.inventory.Container;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.inventory.Slot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.math.MathHelper;

/** Mapping-specific client access, deliberately outside all common entry/network/server classes. */
public final class ClientPlatform {
    private static final String[] MAIN_SLOT_KEYS = new String[36];
    static {
        for (int i = 0; i < MAIN_SLOT_KEYS.length; i++) MAIN_SLOT_KEYS[i] = "inventory/" + i;
    }

    private static Minecraft mc() { return Minecraft.getMinecraft(); }
    public static boolean available() { return mc().player != null && mc().world != null; }
    public static ItemStack boots() { Minecraft mc = mc(); return mc.player.getItemStackFromSlot(EntityEquipmentSlot.FEET); }
    public static ItemStack leggings() { Minecraft mc = mc(); return mc.player.getItemStackFromSlot(EntityEquipmentSlot.LEGS); }
    public static Object worldToken() { return mc().world; }
    public static Object dimension() { Minecraft mc = mc(); return mc.player.dimension; }
    public static UUID uuid() { Minecraft mc = mc(); return mc.player.getUniqueID(); }
    public static java.nio.file.Path gameDir() { return mc().gameDir.toPath(); }

    public static String serverKey() {
        Minecraft mc = mc();
        if (mc.getCurrentServerData() != null) return mc.getCurrentServerData().serverIP;
        return io.github.bingkkni.dirtyshoe.core.AtomicFiles.formatSocketAddress(mc.getConnection().getNetworkManager().getRemoteAddress());
    }

    public static boolean connected() {
        Minecraft mc = mc();
        return mc.getConnection() != null && mc.getConnection().getNetworkManager().isChannelOpen();
    }

    public static void tell(String text) {
        Minecraft mc = mc();
        if (mc.player != null) mc.player.sendMessage(new net.minecraft.util.text.TextComponentString("§6[DirtyShoe] " + text));
    }

    public static boolean present(UUID uuid) {
        Minecraft mc = mc();
        return mc.world != null && mc.world.getPlayerEntityByUUID(uuid) != null;
    }

    public static List<SlotEntry> slots() {
        Minecraft mc = mc();
        InventoryPlayer inv = mc.player.inventory;
        List<SlotEntry> slots = new ArrayList<SlotEntry>(8);
        for (int i = 0, n = inv.mainInventory.size(); i < n; i++) {
            ItemStack stack = inv.mainInventory.get(i);
            if (ArmorIdentity.eligible(stack)) {
                String key = i < MAIN_SLOT_KEYS.length ? MAIN_SLOT_KEYS[i] : "inventory/" + i;
                addEligible(slots, key, SlotType.PLAYER_INVENTORY, stack);
            }
        }
        if (inv.armorInventory.size() > 0) {
            ItemStack feet = inv.armorInventory.get(0);
            if (ArmorIdentity.eligible(feet)) addEligible(slots, "feet", SlotType.EQUIPPED_FEET, feet);
        }
        if (inv.armorInventory.size() > 1) {
            ItemStack legs = inv.armorInventory.get(1);
            if (ArmorIdentity.eligible(legs)) addEligible(slots, "legs", SlotType.EQUIPPED_LEGS, legs);
        }
        for (int i = 0, n = inv.offHandInventory.size(); i < n; i++) {
            ItemStack stack = inv.offHandInventory.get(i);
            if (ArmorIdentity.eligible(stack)) {
                addEligible(slots, "inventory/" + (40 + i), SlotType.PLAYER_INVENTORY, stack);
            }
        }
        Container menu = mc.player.openContainer;
        if (externalOpen() && menu != null) {
            int winId = menu.windowId;
            for (int i = 0, n = menu.inventorySlots.size(); i < n; i++) {
                Slot slot = menu.inventorySlots.get(i);
                if (slot.inventory != inv) {
                    ItemStack stack = slot.getStack();
                    if (ArmorIdentity.eligible(stack)) {
                        addEligible(slots, "external/" + winId + "/" + i, SlotType.EXTERNAL_CONTAINER, stack);
                    }
                }
            }
        }
        ItemStack cursor = inv.getItemStack();
        if (ArmorIdentity.eligible(cursor)) {
            addEligible(slots, "cursor", SlotType.CURSOR, cursor);
        }
        return slots;
    }

    private static void addEligible(List<SlotEntry> list, String key, SlotType type, ItemStack stack) {
        String signature = ArmorIdentity.canonicalSignature(stack);
        if (signature != null) list.add(new SlotEntry(key, type, signature));
    }

    public static boolean externalOpen() {
        Minecraft mc = mc();
        return mc.player.openContainer != null && mc.player.openContainer != mc.player.inventoryContainer;
    }

    public static int containerId() {
        Minecraft mc = mc();
        return mc.player.openContainer == null ? 0 : mc.player.openContainer.windowId;
    }

    public static void tickMemory(PluginArmorMemory memory) {
        final Minecraft mc = mc();
        double radius = memory.dropSearchRadius();
        double maxDistSq = radius * radius;
        List<WorldDropSnapshot> drops = Collections.emptyList();
        List<OtherPlayerPos> others = Collections.emptyList();
        List<Entity> entities = mc.world.loadedEntityList;
        for (int i = 0, n = entities.size(); i < n; i++) {
            Entity entity = entities.get(i);
            if (entity instanceof EntityItem) {
                if (entity.getDistanceSq(mc.player) > maxDistSq) continue;
                ItemStack stack = ((EntityItem) entity).getItem();
                if (!ArmorIdentity.eligible(stack)) continue;
                String signature = ArmorIdentity.canonicalSignature(stack);
                if (signature != null) {
                    if (drops.isEmpty()) drops = new ArrayList<WorldDropSnapshot>(4);
                    drops.add(new WorldDropSnapshot(entity.getEntityId(), signature,
                        entity.posX, entity.posY, entity.posZ,
                        MathHelper.floor(entity.posX) >> 4, MathHelper.floor(entity.posZ) >> 4));
                }
            } else if (entity instanceof EntityPlayer && entity != mc.player) {
                if (entity.getDistanceSq(mc.player) <= 64.0) {
                    if (others.isEmpty()) others = new ArrayList<OtherPlayerPos>(4);
                    others.add(new OtherPlayerPos(entity.posX, entity.posY, entity.posZ));
                }
            }
        }
        memory.tick(slots(), externalOpen(), containerId(), drops, others,
            mc.player.posX, mc.player.posY, mc.player.posZ,
            (cx, cz) -> mc.world.getChunkProvider().getLoadedChunk(cx, cz) != null);
    }
}
