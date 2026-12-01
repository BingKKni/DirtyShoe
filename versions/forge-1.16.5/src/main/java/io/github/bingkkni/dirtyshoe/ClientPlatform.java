package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.player.AbstractClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.inventory.container.Container;
import net.minecraft.inventory.EquipmentSlotType;

/** Mapping-specific client access, deliberately outside all common entry/network/server classes. */
public final class ClientPlatform {
    private static Minecraft mc() { return Minecraft.getInstance(); }
    public static boolean available() { return mc().player != null && mc().level != null; }
    public static ItemStack boots() { Minecraft mc = mc(); return mc.player.getItemBySlot(EquipmentSlotType.FEET); }
    public static ItemStack leggings() { Minecraft mc = mc(); return mc.player.getItemBySlot(EquipmentSlotType.LEGS); }
    public static Object worldToken() { return mc().level; }
    public static Object dimension() { Minecraft mc = mc(); return mc.level.dimension(); }
    public static UUID uuid() { Minecraft mc = mc(); return mc.player.getUUID(); }
    public static java.nio.file.Path gameDir() { return mc().gameDirectory.toPath(); }
    public static String serverKey() {
        Minecraft mc = mc();
        if (mc.getCurrentServer() != null) return mc.getCurrentServer().ip;
        java.net.SocketAddress address = mc.getConnection().getConnection().getRemoteAddress();
        if (address instanceof java.net.InetSocketAddress) {
            java.net.InetSocketAddress inet = (java.net.InetSocketAddress) address;
            String host = inet.getHostString();
            return (host.indexOf(':') < 0 ? host : "[" + host + "]") + ":" + inet.getPort();
        }
        return String.valueOf(address);
    }
    public static boolean connected() {
        Minecraft mc = mc();
        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }
    public static void tell(String text) { Minecraft mc = mc(); if (mc.player != null) mc.player.displayClientMessage(new net.minecraft.util.text.StringTextComponent(text), false); }
    public static boolean present(UUID uuid) {
        Minecraft mc = mc();
        return mc.level != null && mc.level.getPlayerByUUID(uuid) != null;
    }
    public static List<SlotEntry> slots() {
        Minecraft mc = mc(); List<SlotEntry> slots = new ArrayList<SlotEntry>();
        for (int i = 0; i < mc.player.inventory.getContainerSize(); i++) {
            ItemStack stack = mc.player.inventory.getItem(i);
            add(slots, i == 36 ? "feet" : i == 37 ? "legs" : "inventory/" + i,
                i == 36 ? SlotType.EQUIPPED_FEET : i == 37 ? SlotType.EQUIPPED_LEGS : SlotType.PLAYER_INVENTORY, stack);
        }
        Container menu = mc.player.containerMenu;
        if (externalOpen() && menu != null) for (int i = 0; i < menu.slots.size(); i++) {
            net.minecraft.inventory.container.Slot slot = menu.slots.get(i);
            if (slot.container != mc.player.inventory) add(slots, "external/" + containerId() + "/" + i, SlotType.EXTERNAL_CONTAINER, slot.getItem());
        }
        add(slots, "cursor", SlotType.CURSOR, mc.player.inventory.getCarried());
        return slots;
    }
    private static void add(List<SlotEntry> list, String key, SlotType type, ItemStack stack) {
        String signature = ArmorIdentity.canonicalSignature(stack);
        if (signature != null) list.add(new SlotEntry(key, type, signature));
    }
    public static boolean externalOpen() { Minecraft mc = mc(); return mc.player.containerMenu != mc.player.inventoryMenu; }
    public static int containerId() { Minecraft mc = mc(); return mc.player.containerMenu.containerId; }
    public static void tickMemory(PluginArmorMemory memory) {
        Minecraft mc = mc();
        List<WorldDropSnapshot> drops = new ArrayList<WorldDropSnapshot>();
        List<OtherPlayerPos> others = new ArrayList<OtherPlayerPos>();
        Set<Long> loaded = new HashSet<Long>();
        // Query loaded chunks without forcing chunk loads, including tracked drops that disappear this tick.
        int cx = (int) Math.floor(mc.player.getX()) >> 4;
        int cz = (int) Math.floor(mc.player.getZ()) >> 4;
        for (int x = cx - 7; x <= cx + 7; x++) for (int z = cz - 7; z <= cz + 7; z++)
            if (mc.level.hasChunk(x, z)) loaded.add(PluginArmorMemory.chunkKey(x, z));
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof ItemEntity) {
                String signature = ArmorIdentity.canonicalSignature(((ItemEntity) entity).getItem());
                if (signature != null && entity.distanceToSqr(mc.player) <= 96 * 96)
                    drops.add(new WorldDropSnapshot(entity.getId(), signature, entity.getX(), entity.getY(), entity.getZ(), (int) Math.floor(entity.getX()) >> 4, (int) Math.floor(entity.getZ()) >> 4));
            } else if (entity instanceof net.minecraft.entity.player.PlayerEntity && entity != mc.player) others.add(new OtherPlayerPos(entity.getX(), entity.getY(), entity.getZ()));
        }
        memory.tick(slots(), externalOpen(), containerId(), drops, others, mc.player.getX(), mc.player.getY(), mc.player.getZ(), loaded);
    }
}
