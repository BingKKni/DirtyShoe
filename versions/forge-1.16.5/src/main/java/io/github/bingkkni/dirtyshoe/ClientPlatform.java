package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.entity.item.ItemEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.inventory.container.Container;
import net.minecraft.inventory.container.Slot;
import net.minecraft.item.ItemStack;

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
        return io.github.bingkkni.dirtyshoe.core.AtomicFiles.formatSocketAddress(mc.getConnection().getConnection().getRemoteAddress());
    }
    public static boolean connected() {
        Minecraft mc = mc();
        return mc.getConnection() != null && mc.getConnection().getConnection().isConnected();
    }
    public static void tell(String text) {
        Minecraft mc = mc();
        if (mc.player != null) mc.player.displayClientMessage(DirtyCommands.legacy("§6[DirtyShoe] " + text), false);
    }
    public static boolean present(UUID uuid) {
        Minecraft mc = mc();
        return mc.level != null && mc.level.getPlayerByUUID(uuid) != null;
    }
    public static List<SlotEntry> slots() {
        Minecraft mc = mc();
        List<SlotEntry> slots = new ArrayList<SlotEntry>(8);
        for (int i = 0; i < mc.player.inventory.getContainerSize(); i++) {
            ItemStack stack = mc.player.inventory.getItem(i);
            if (!ArmorIdentity.eligible(stack)) continue;
            add(slots, i == 36 ? "feet" : i == 37 ? "legs" : "inventory/" + i,
                i == 36 ? SlotType.EQUIPPED_FEET : i == 37 ? SlotType.EQUIPPED_LEGS : SlotType.PLAYER_INVENTORY, stack);
        }
        Container menu = mc.player.containerMenu;
        if (externalOpen() && menu != null) {
            int cid = containerId();
            for (int i = 0; i < menu.slots.size(); i++) {
                Slot slot = menu.slots.get(i);
                if (slot.container != mc.player.inventory) {
                    ItemStack stack = slot.getItem();
                    if (ArmorIdentity.eligible(stack)) {
                        add(slots, "external/" + cid + "/" + i, SlotType.EXTERNAL_CONTAINER, stack);
                    }
                }
            }
        }
        ItemStack carried = mc.player.inventory.getCarried();
        if (ArmorIdentity.eligible(carried)) add(slots, "cursor", SlotType.CURSOR, carried);
        return slots;
    }
    private static void add(List<SlotEntry> list, String key, SlotType type, ItemStack stack) {
        String signature = ArmorIdentity.canonicalSignature(stack);
        if (signature != null) list.add(new SlotEntry(key, type, signature));
    }
    public static boolean externalOpen() { Minecraft mc = mc(); return mc.player.containerMenu != mc.player.inventoryMenu; }
    public static int containerId() { Minecraft mc = mc(); return mc.player.containerMenu.containerId; }
    public static void tickMemory(PluginArmorMemory memory) {
        final Minecraft mc = mc();
        final ClientWorld level = mc.level;
        double radius = memory.dropSearchRadius();
        double maxDistSqr = radius * radius;
        List<WorldDropSnapshot> drops = new ArrayList<WorldDropSnapshot>(4);
        for (Entity entity : level.entitiesForRendering()) {
            if (entity instanceof ItemEntity) {
                if (entity.distanceToSqr(mc.player) > maxDistSqr) continue;
                ItemStack item = ((ItemEntity) entity).getItem();
                if (!ArmorIdentity.eligible(item)) continue;
                String signature = ArmorIdentity.canonicalSignature(item);
                if (signature != null) {
                    drops.add(new WorldDropSnapshot(entity.getId(), signature,
                        entity.getX(), entity.getY(), entity.getZ(),
                        (int) Math.floor(entity.getX()) >> 4, (int) Math.floor(entity.getZ()) >> 4));
                }
            }
        }
        List<? extends PlayerEntity> players = level.players();
        List<OtherPlayerPos> others = players.size() <= 1
            ? Collections.<OtherPlayerPos>emptyList()
            : new ArrayList<OtherPlayerPos>(players.size() - 1);
        if (players.size() > 1) {
            for (PlayerEntity p : players) {
                if (p != mc.player) others.add(new OtherPlayerPos(p.getX(), p.getY(), p.getZ()));
            }
        }
        memory.tick(slots(), externalOpen(), containerId(), drops, others,
            mc.player.getX(), mc.player.getY(), mc.player.getZ(),
            new ChunkLoadedPredicate() {
                @Override public boolean isLoaded(int cx, int cz) { return level.hasChunk(cx, cz); }
            });
    }
}
