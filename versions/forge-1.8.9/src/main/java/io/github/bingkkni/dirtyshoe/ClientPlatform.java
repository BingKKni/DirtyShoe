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
        return io.github.bingkkni.dirtyshoe.core.AtomicFiles.formatSocketAddress(mc.getNetHandler().getNetworkManager().getRemoteAddress());
    }
    public static boolean connected() {
        Minecraft mc = mc();
        return mc.getNetHandler() != null && mc.getNetHandler().getNetworkManager().isChannelOpen();
    }
    public static void tell(String text) { Minecraft mc = mc(); if (mc.thePlayer != null) mc.thePlayer.addChatMessage(new net.minecraft.util.ChatComponentText("§6[DirtyShoe] " + text)); }
    public static boolean present(UUID uuid) {
        Minecraft mc = mc();
        return mc.theWorld != null && mc.theWorld.getPlayerEntityByUUID(uuid) != null;
    }
    private static final net.minecraft.util.BlockPos.MutableBlockPos CHUNK_CHECK_POS = new net.minecraft.util.BlockPos.MutableBlockPos();

    public static List<SlotEntry> slots() {
        Minecraft mc = mc();
        List<SlotEntry> slots = new ArrayList<SlotEntry>(4);
        int invSize = mc.thePlayer.inventory.getSizeInventory();
        for (int i = 0; i < invSize; i++) {
            ItemStack stack = mc.thePlayer.inventory.getStackInSlot(i);
            if (!ArmorIdentity.eligible(stack)) continue;
            add(slots, i == 36 ? "feet" : i == 37 ? "legs" : "inventory/" + i,
                i == 36 ? SlotType.EQUIPPED_FEET : i == 37 ? SlotType.EQUIPPED_LEGS : SlotType.PLAYER_INVENTORY, stack);
        }
        Container menu = mc.thePlayer.openContainer;
        if (externalOpen() && menu != null) {
            int winId = containerId();
            List<net.minecraft.inventory.Slot> invSlots = menu.inventorySlots;
            for (int i = 0, size = invSlots.size(); i < size; i++) {
                net.minecraft.inventory.Slot slot = invSlots.get(i);
                if (slot.inventory != mc.thePlayer.inventory) {
                    ItemStack stack = slot.getStack();
                    if (ArmorIdentity.eligible(stack)) {
                        add(slots, "external/" + winId + "/" + i, SlotType.EXTERNAL_CONTAINER, stack);
                    }
                }
            }
        }
        ItemStack cursor = mc.thePlayer.inventory.getItemStack();
        if (ArmorIdentity.eligible(cursor)) add(slots, "cursor", SlotType.CURSOR, cursor);
        return slots;
    }

    private static void add(List<SlotEntry> list, String key, SlotType type, ItemStack stack) {
        String signature = ArmorIdentity.canonicalSignature(stack);
        if (signature != null) list.add(new SlotEntry(key, type, signature));
    }

    public static boolean externalOpen() { Minecraft mc = mc(); return mc.thePlayer.openContainer != mc.thePlayer.inventoryContainer; }
    public static int containerId() { Minecraft mc = mc(); return mc.thePlayer.openContainer.windowId; }

    public static void tickMemory(PluginArmorMemory memory) {
        final Minecraft mc = mc();
        double radius = memory.dropSearchRadius();
        double maxDistSq = radius * radius;
        List<WorldDropSnapshot> drops = Collections.emptyList();
        List<OtherPlayerPos> others = Collections.emptyList();
        List<Entity> entities = mc.theWorld.loadedEntityList;
        for (int i = 0, size = entities.size(); i < size; i++) {
            Entity entity = entities.get(i);
            if (entity instanceof EntityItem) {
                if (entity.getDistanceSqToEntity(mc.thePlayer) > maxDistSq) continue;
                ItemStack stack = ((EntityItem) entity).getEntityItem();
                if (!ArmorIdentity.eligible(stack)) continue;
                String signature = ArmorIdentity.canonicalSignature(stack);
                if (signature != null) {
                    if (drops.isEmpty()) drops = new ArrayList<WorldDropSnapshot>(4);
                    drops.add(new WorldDropSnapshot(
                        entity.getEntityId(), signature, entity.posX, entity.posY, entity.posZ,
                        net.minecraft.util.MathHelper.floor_double(entity.posX) >> 4,
                        net.minecraft.util.MathHelper.floor_double(entity.posZ) >> 4
                    ));
                }
            } else if (entity instanceof net.minecraft.entity.player.EntityPlayer && entity != mc.thePlayer) {
                if (others.isEmpty()) others = new ArrayList<OtherPlayerPos>(4);
                others.add(new OtherPlayerPos(entity.posX, entity.posY, entity.posZ));
            }
        }
        // Query loaded chunks lazily without forcing chunk loads or allocating BlockPos / HashSet per tick.
        memory.tick(slots(), externalOpen(), containerId(), drops, others,
            mc.thePlayer.posX, mc.thePlayer.posY, mc.thePlayer.posZ,
            new ChunkLoadedPredicate() {
                @Override
                public boolean isLoaded(int chunkX, int chunkZ) {
                    return mc.theWorld != null && mc.theWorld.isBlockLoaded(CHUNK_CHECK_POS.set(chunkX << 4, 64, chunkZ << 4));
                }
            });
    }
}
