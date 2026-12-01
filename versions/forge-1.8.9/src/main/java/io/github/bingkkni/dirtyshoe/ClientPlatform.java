package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.AbstractClientPlayer;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.item.ItemStack;
import net.minecraft.inventory.Container;


/** Mapping-specific client access, deliberately outside all common entry/network/server classes. */
public final class ClientPlatform {
    private static Minecraft mc() { return Minecraft.getMinecraft(); }
    public static boolean available() { return mc().thePlayer != null && mc().theWorld != null; }
    public static ItemStack boots() { Minecraft mc = mc(); return mc.thePlayer.getCurrentArmor(0); }
    public static ItemStack leggings() { Minecraft mc = mc(); return mc.thePlayer.getCurrentArmor(1); }
    public static Object worldToken() { return mc().theWorld; }
    public static Object dimension() { Minecraft mc = mc(); return mc.thePlayer.dimension; }
    public static UUID uuid() { Minecraft mc = mc(); return mc.thePlayer.getUniqueID(); }
    public static java.nio.file.Path gameDir() { return mc().mcDataDir.toPath(); }
    public static String serverKey() {
        Minecraft mc = mc();
        if (mc.getCurrentServerData() != null) return mc.getCurrentServerData().serverIP;
        java.net.SocketAddress address = mc.getNetHandler().getNetworkManager().getRemoteAddress();
        if (address instanceof java.net.InetSocketAddress) {
            java.net.InetSocketAddress inet = (java.net.InetSocketAddress) address;
            String host = inet.getHostString();
            return (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + inet.getPort();
        }
        return String.valueOf(address);
    }
    public static boolean connected() {
        Minecraft mc = mc();
        return mc.getNetHandler() != null && mc.getNetHandler().getNetworkManager().isChannelOpen();
    }
    public static void tell(String text) { Minecraft mc = mc(); if (mc.thePlayer != null) mc.thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText(text)); }
    public static boolean present(UUID uuid) {
        Minecraft mc = mc();
        return mc.theWorld != null && mc.theWorld.getPlayerEntityByUUID(uuid) != null;
    }
    public static List<SlotEntry> slots() {
        Minecraft mc = mc(); List<SlotEntry> slots = new ArrayList<SlotEntry>();
        for (int i = 0; i < mc.thePlayer.inventory.getSizeInventory(); i++) {
            ItemStack stack = mc.thePlayer.inventory.getStackInSlot(i);
            add(slots, i == 36 ? "feet" : i == 37 ? "legs" : "inventory/" + i,
                i == 36 ? SlotType.EQUIPPED_FEET : i == 37 ? SlotType.EQUIPPED_LEGS : SlotType.PLAYER_INVENTORY, stack);
        }
        Container menu = mc.thePlayer.openContainer;
        if (externalOpen() && menu != null) for (int i = 0; i < menu.inventorySlots.size(); i++) {
            net.minecraft.inventory.Slot slot = menu.inventorySlots.get(i);
            if (slot.inventory != mc.thePlayer.inventory) add(slots, "external/" + containerId() + "/" + i, SlotType.EXTERNAL_CONTAINER, slot.getStack());
        }
        add(slots, "cursor", SlotType.CURSOR, mc.thePlayer.inventory.getItemStack());
        return slots;
    }
    private static void add(List<SlotEntry> list, String key, SlotType type, ItemStack stack) {
        String signature = ArmorIdentity.canonicalSignature(stack);
        if (signature != null) list.add(new SlotEntry(key, type, signature));
    }
    public static boolean externalOpen() { Minecraft mc = mc(); return mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer; }
    public static int containerId() { Minecraft mc = mc(); return mc.thePlayer.openContainer.windowId; }
    public static void tickMemory(PluginArmorMemory memory) {
        Minecraft mc = mc();
        List<WorldDropSnapshot> drops = new ArrayList<WorldDropSnapshot>();
        List<OtherPlayerPos> others = new ArrayList<OtherPlayerPos>();
        Set<Long> loaded = new HashSet<Long>();
        // Query loaded chunks without forcing chunk loads, including tracked drops that disappear this tick.
        int cx = (int) Math.floor(mc.thePlayer.posX) >> 4;
        int cz = (int) Math.floor(mc.thePlayer.posZ) >> 4;
        for (int x = cx - 7; x <= cx + 7; x++) for (int z = cz - 7; z <= cz + 7; z++)
            if (mc.theWorld.isBlockLoaded(new net.minecraft.util.BlockPos(x << 4, 0, z << 4))) loaded.add(PluginArmorMemory.chunkKey(x, z));
        for (Entity entity : mc.theWorld.loadedEntityList) {
            if (entity instanceof EntityItem) {
                String signature = ArmorIdentity.canonicalSignature(((EntityItem) entity).getEntityItem());
                if (signature != null && entity.getDistanceSqToEntity(mc.thePlayer) <= 96 * 96)
                    drops.add(new WorldDropSnapshot(entity.getEntityId(), signature, entity.posX, entity.posY, entity.posZ, (int) Math.floor(entity.posX) >> 4, (int) Math.floor(entity.posZ) >> 4));
            } else if (entity instanceof net.minecraft.entity.player.EntityPlayer && entity != mc.thePlayer) others.add(new OtherPlayerPos(entity.posX, entity.posY, entity.posZ));
        }
        memory.tick(slots(), externalOpen(), containerId(), drops, others, mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ, loaded);
    }
}
