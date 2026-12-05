package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.entity.player.*;
import net.minecraft.item.ItemStack;
import net.minecraft.network.NetworkManager;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.*;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/** All state and world IO run on the server thread, including integrated/LAN servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static final SoilLayer CLEAN_ARMOR_LAYER = new SoilLayer();
    private static DirtyShoeServer active;
    // Forge 1.8.9's EventBus does not support Class/static subscribers.
    public static final class Events {
        @SubscribeEvent public void login(PlayerEvent.PlayerLoggedInEvent event) { DirtyShoeServer.login(event); }
        @SubscribeEvent public void logout(PlayerEvent.PlayerLoggedOutEvent event) { DirtyShoeServer.logout(event); }
        @SubscribeEvent public void respawn(PlayerEvent.PlayerRespawnEvent event) { DirtyShoeServer.respawn(event); }
        @SubscribeEvent public void death(LivingDeathEvent event) { DirtyShoeServer.death(event); }
        @SubscribeEvent public void dimension(PlayerEvent.PlayerChangedDimensionEvent event) { DirtyShoeServer.dimension(event); }
        @SubscribeEvent public void save(WorldEvent.Save event) { DirtyShoeServer.save(event); }
        @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) { DirtyShoeServer.tick(event); }
    }
    private final MinecraftServer server;
    private final Method getPublicMethod;
    private final DirtyShoeServerCore core;
    private final Set<UUID> joined = new HashSet<UUID>();
    private final Map<UUID, String[]> hydrated = new HashMap<UUID, String[]>();
    private final Set<String> seenArmorIds = new HashSet<String>();
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        this.getPublicMethod = resolveGetPublicMethod(server.getClass());
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(worldRoot(), this::logWarn));
    }
    private static Method resolveGetPublicMethod(Class<?> serverClass) {
        for (String name : new String[] {"getPublic", "func_71344_c"}) {
            try { return serverClass.getMethod(name); }
            catch (NoSuchMethodException ignored) {}
        }
        return null;
    }
    private Path worldRoot() { try {
            if (server.worldServers != null && server.worldServers.length > 0 && server.worldServers[0] != null)
                return server.worldServers[0].getSaveHandler().getWorldDirectory().toPath();
        } catch (RuntimeException ex) { LOG.warn("Cannot resolve overworld directory", ex); }
        File fallback = net.minecraftforge.common.DimensionManager.getCurrentSaveRootDirectory();
        return (fallback == null ? new File(".", server.getFolderName()) : fallback).toPath(); }
    public static void start(MinecraftServer server) { stop(); active = new DirtyShoeServer(server); }
    public static void stop() { if (active != null) { active.core.saveAll(); active = null; } }

    public static void onPayload(EntityPlayerMP player, byte[] data) {
        if (active == null || !real(player) || data == null) return;
        if ((player.isDead || player.getHealth() <= 0f) && data.length > 0 && data[0] == 4) return;
        UUID uuid = player.getUniqueID();
        try {
            DirtyShoeProtocol.Message message = DirtyShoeProtocol.decode(data);
            if (active.core.isAuthenticated(uuid) && message instanceof DirtyShoeProtocol.SyncSelf) {
                DirtyShoeProtocol.SyncSelf sync = (DirtyShoeProtocol.SyncSelf) message;
                String[] equipped = active.getEquippedArmorIds(uuid);
                String[] supplied = {sync.bootsId, sync.leggingsId};
                for (int i = 0; i < 2; i++) {
                    if (equipped[i] != null && !equipped[i].equals(supplied[i])) {
                        active.hydrateCleanSlot(uuid, i, equipped[i]);
                    }
                }
            }
            active.core.onMessage(uuid, message);
        } catch (java.io.IOException | RuntimeException ex) { LOG.warn("Invalid DirtyShoe packet from " + uuid, ex); }
    }
    private static boolean real(EntityPlayerMP player) {
        if (player == null || player instanceof FakePlayer || player.playerNetServerHandler == null) return false;
        if (player.getClass() != EntityPlayerMP.class) {
            String cls = player.getClass().getName().toLowerCase(Locale.ROOT);
            if (cls.contains("fake") || cls.contains("npc")) return false;
        }
        NetworkManager netManager = player.playerNetServerHandler.netManager;
        return netManager != null && netManager.isChannelOpen() && netManager.getRemoteAddress() != null;
    }
    private EntityPlayerMP player(UUID uuid) { return server.getConfigurationManager().getPlayerByUUID(uuid); }
    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP) active.join((EntityPlayerMP) event.player);
    }
    private void join(EntityPlayerMP player) {
        if (real(player) && joined.add(player.getUniqueID())) core.onPlayerJoin(player.getUniqueID());
    }
    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (active == null || !(event.player instanceof EntityPlayerMP) || event.player instanceof FakePlayer) return;
        UUID uuid = event.player.getUniqueID();
        if (uuid == null) return;
        active.joined.remove(uuid);
        active.hydrated.remove(uuid);
        active.core.onPlayerLogout(uuid);
    }
    @SubscribeEvent public static void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) event.player;
            if (real(player)) active.core.onPlayerRespawn(player.getUniqueID());
        }
    }
    @SubscribeEvent public static void death(LivingDeathEvent event) {
        if (active != null && event.entityLiving instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) event.entityLiving;
            if (real(player)) active.core.onPlayerDeath(player.getUniqueID());
        }
    }
    @SubscribeEvent public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP && real((EntityPlayerMP) event.player)) active.core.onDimensionChanged(event.player.getUniqueID());
    }
    @SubscribeEvent public static void save(WorldEvent.Save event) {
        if (active != null && !event.world.isRemote && event.world.provider != null && event.world.provider.getDimensionId() == 0) {
            active.core.saveDirty();
        }
    }
    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (active == null || event.phase != TickEvent.Phase.END) return;
        active.tickServer();
    }
    private static boolean ensureStackId(ItemStack stack, Set<String> ids) {
        if (!ArmorIdentity.eligible(stack)) return false;
        String before = ArmorIdentity.id(stack);
        ArmorIdentity.ensureId(stack, ids);
        return !Objects.equals(before, ArmorIdentity.id(stack));
    }
    private void tickServer() {
        seenArmorIds.clear();
        List<EntityPlayerMP> playerList = server.getConfigurationManager().playerEntityList;
        for (int pIdx = 0, pLen = playerList.size(); pIdx < pLen; pIdx++) {
            EntityPlayerMP player = playerList.get(pIdx);
            if (!real(player)) continue;
            boolean modified = false;
            ItemStack boots = player.getCurrentArmor(0);
            ItemStack legs = player.getCurrentArmor(1);
            if (boots != null) modified |= ensureStackId(boots, seenArmorIds);
            if (legs != null && legs != boots) modified |= ensureStackId(legs, seenArmorIds);
            ItemStack[] main = player.inventory.mainInventory;
            for (int i = 0; i < main.length; i++) {
                ItemStack stack = main[i];
                if (stack != null && stack != boots && stack != legs) {
                    modified |= ensureStackId(stack, seenArmorIds);
                }
            }
            ItemStack cursor = player.inventory.getItemStack();
            if (cursor != null && cursor != boots && cursor != legs) {
                modified |= ensureStackId(cursor, seenArmorIds);
            }
            if (modified) {
                player.inventory.markDirty();
                if (player.inventoryContainer != null) player.inventoryContainer.detectAndSendChanges();
            }
            join(player);
        }
        core.tick();
        // The shared core hydrates stored dirty armor; only acknowledge NEW clean IDs explicitly.
        for (int pIdx = 0, pLen = playerList.size(); pIdx < pLen; pIdx++) {
            EntityPlayerMP p = playerList.get(pIdx);
            if (!real(p)) continue;
            UUID uuid = p.getUniqueID();
            if (!core.isAuthenticated(uuid)) continue;
            String bId = ArmorIdentity.id(p.getCurrentArmor(0));
            String lId = ArmorIdentity.id(p.getCurrentArmor(1));
            String[] old = hydrated.get(uuid);
            if (old == null) {
                old = new String[2];
                hydrated.put(uuid, old);
            }
            if (bId != null && !bId.equals(old[0])) hydrateCleanIfNeeded(uuid, bId);
            if (lId != null && !lId.equals(old[1])) hydrateCleanIfNeeded(uuid, lId);
            old[0] = bId;
            old[1] = lId;
        }
    }
    private void hydrateCleanSlot(UUID uuid, int slot, String id) {
        String[] old = hydrated.get(uuid);
        if (old == null) {
            old = new String[2];
            hydrated.put(uuid, old);
        }
        if (!id.equals(old[slot])) {
            hydrateCleanIfNeeded(uuid, id);
            old[slot] = id;
        }
    }
    private void hydrateCleanIfNeeded(UUID uuid, String id) {
        if (core.armorData(id) != null) return;
        try { sendToPlayer(uuid, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ArmorData(id, CLEAN_ARMOR_LAYER))); }
        catch (java.io.IOException ex) { logWarn("Cannot hydrate armor", ex); }
    }
    @Override public void sendToPlayer(UUID uuid, byte[] payload) { EntityPlayerMP p = player(uuid); if (real(p)) DirtyShoeNetwork.sendToPlayer(p, payload); }
    @Override public void disconnectPlayer(UUID uuid, String reason) {
        EntityPlayerMP p = player(uuid); if (real(p)) p.playerNetServerHandler.kickPlayerFromServer(reason);
    }
    @Override public boolean isMultiplayer() { return !server.isSinglePlayer() || isLanPublished(); }
    private boolean isLanPublished() {
        if (getPublicMethod == null) return false;
        try { return Boolean.TRUE.equals(getPublicMethod.invoke(server)); }
        catch (ReflectiveOperationException ignored) { return false; }
    }
    @Override public boolean hasOpPermission(UUID uuid) {
        EntityPlayerMP p = player(uuid);
        if (!real(p)) return false;
        if (server.isSinglePlayer() && server.getServerOwner() != null && p.getName().equalsIgnoreCase(server.getServerOwner())) {
            return true;
        }
        return p.canCommandSenderUseCommand(2, "dirtyshoe");
    }
    @Override public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        if (hasOpPermission(uuid)) return true;
        EntityPlayerMP p = player(uuid);
        if (!real(p)) return false;
        Boolean ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext.booleanValue();
        return perm != null && perm.defaultAllowInMultiplayer;
    }
    @Override public boolean isRealPlayer(UUID uuid) { return real(player(uuid)); }
    @Override public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<UUID>();
        for (EntityPlayerMP p : server.getConfigurationManager().playerEntityList) if (real(p)) result.add(p.getUniqueID());
        return result;
    }
    @Override public String getDimensionKey(UUID uuid) { EntityPlayerMP p = player(uuid); return p == null ? null : Integer.toString(p.dimension); }
    @Override public double[] getPlayerPos(UUID uuid) { EntityPlayerMP p = player(uuid); return p == null ? null : new double[] { p.posX, p.posY, p.posZ }; }
    @Override public String[] getEquippedArmorIds(UUID uuid) {
        EntityPlayerMP player = player(uuid); return player == null ? new String[2] : new String[] { ArmorIdentity.id(player.getCurrentArmor(0)), ArmorIdentity.id(player.getCurrentArmor(1)) };
    }
    @Override public void logInfo(String message) { LOG.info(message); }
    @Override public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
