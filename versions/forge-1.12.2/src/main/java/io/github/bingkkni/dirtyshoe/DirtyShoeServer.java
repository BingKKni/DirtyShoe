package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.entity.player.*;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.TextComponentString;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.server.permission.DefaultPermissionHandler;
import net.minecraftforge.server.permission.PermissionAPI;
import org.apache.logging.log4j.*;

/** All state and world IO run on the server thread, including integrated/LAN servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static final SoilLayer EMPTY_LAYER = new SoilLayer();
    private static DirtyShoeServer active;
    private final MinecraftServer server;
    private final DirtyShoeServerCore core;
    private final Method getPublicMethod;
    private final Set<UUID> joined = new HashSet<UUID>();
    private final Map<UUID, String[]> hydrated = new HashMap<UUID, String[]>();
    private final Set<String> seenArmorIds = new HashSet<String>();

    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        Method pub = null;
        for (String method : new String[] {"getPublic", "func_71344_c"}) {
            try {
                pub = server.getClass().getMethod(method);
                break;
            } catch (ReflectiveOperationException ignored) {}
        }
        this.getPublicMethod = pub;
        this.core = new DirtyShoeServerCore(this, new WorldDirtyStorage(worldRoot(), this::logWarn));
    }

    private Path worldRoot() {
        try {
            if (server.getEntityWorld() != null) {
                return server.getEntityWorld().getSaveHandler().getWorldDirectory().toPath();
            }
        } catch (RuntimeException ex) {
            LOG.warn("Cannot resolve overworld directory", ex);
        }
        File fallback = net.minecraftforge.common.DimensionManager.getCurrentSaveRootDirectory();
        return (fallback == null ? new File(".", server.getFolderName()) : fallback).toPath();
    }

    public static void start(MinecraftServer server) { stop(); active = new DirtyShoeServer(server); }
    public static void stop() { if (active != null) { active.core.saveAll(); active = null; } }

    public static void onPayload(EntityPlayerMP player, byte[] data) {
        if (active == null || data == null || !real(player)) return;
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
                        active.hydrateSnapshot(uuid, equipped[i]);
                    }
                }
            }
            active.core.onMessage(uuid, message);
        } catch (java.io.IOException | RuntimeException ex) {
            LOG.warn("Invalid DirtyShoe packet from " + uuid, ex);
        }
    }

    private static boolean real(EntityPlayerMP player) {
        if (player == null || player instanceof FakePlayer || player.connection == null) return false;
        if (player.connection.netManager == null
                || !player.connection.netManager.isChannelOpen()
                || player.connection.netManager.getRemoteAddress() == null) {
            return false;
        }
        if (player.getClass() != EntityPlayerMP.class) {
            String cls = player.getClass().getName().toLowerCase(Locale.ROOT);
            if (cls.contains("fake") || cls.contains("npc")) return false;
        }
        return true;
    }

    private EntityPlayerMP player(UUID uuid) { return server.getPlayerList().getPlayerByUUID(uuid); }

    @SubscribeEvent
    public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP) active.join((EntityPlayerMP) event.player);
    }

    private void join(EntityPlayerMP player) {
        if (real(player) && joined.add(player.getUniqueID())) core.onPlayerJoin(player.getUniqueID());
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (active == null || !(event.player instanceof EntityPlayerMP)) return;
        UUID uuid = event.player.getUniqueID();
        active.joined.remove(uuid);
        active.hydrated.remove(uuid);
        active.core.onPlayerLogout(uuid);
    }

    @SubscribeEvent
    public static void death(LivingDeathEvent event) {
        if (active != null && event.getEntityLiving() instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) event.getEntityLiving();
            if (real(player)) active.core.onPlayerDeath(player.getUniqueID());
        }
    }

    @SubscribeEvent
    public static void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (active != null && !event.isEndConquered() && event.player instanceof EntityPlayerMP) {
            EntityPlayerMP player = (EntityPlayerMP) event.player;
            if (real(player)) active.core.onPlayerRespawn(player.getUniqueID());
        }
    }

    @SubscribeEvent
    public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP && real((EntityPlayerMP) event.player)) {
            active.core.onDimensionChanged(event.player.getUniqueID());
        }
    }

    @SubscribeEvent
    public static void save(WorldEvent.Save event) {
        if (active != null && !event.getWorld().isRemote && event.getWorld().provider.getDimension() == 0) {
            active.core.saveDirty();
        }
    }

    @SubscribeEvent
    public static void tick(TickEvent.ServerTickEvent event) {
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
        List<EntityPlayerMP> onlineList = server.getPlayerList().getPlayers();
        for (int pIdx = 0, pCount = onlineList.size(); pIdx < pCount; pIdx++) {
            EntityPlayerMP player = onlineList.get(pIdx);
            if (!real(player)) continue;
            boolean modified = false;
            for (int i = 0, n = player.inventory.armorInventory.size(); i < n; i++) {
                modified |= ensureStackId(player.inventory.armorInventory.get(i), seenArmorIds);
            }
            for (int i = 0, n = player.inventory.mainInventory.size(); i < n; i++) {
                modified |= ensureStackId(player.inventory.mainInventory.get(i), seenArmorIds);
            }
            for (int i = 0, n = player.inventory.offHandInventory.size(); i < n; i++) {
                modified |= ensureStackId(player.inventory.offHandInventory.get(i), seenArmorIds);
            }
            modified |= ensureStackId(player.inventory.getItemStack(), seenArmorIds);
            if (modified) {
                player.inventory.markDirty();
                if (player.inventoryContainer != null) {
                    player.inventoryContainer.detectAndSendChanges();
                }
            }
            join(player);
        }
        core.tick();
        // The shared core hydrates stored dirty armor; also acknowledge NEW clean IDs explicitly.
        for (UUID uuid : getOnlinePlayers()) {
            if (!core.isAuthenticated(uuid)) continue;
            String[] idsNow = getEquippedArmorIds(uuid), old = hydrated.get(uuid);
            for (int i = 0; i < 2; i++) {
                if (idsNow[i] != null && (old == null || !Objects.equals(old[i], idsNow[i]))) {
                    if (core.armorData(idsNow[i]) == null) {
                        hydrateSnapshot(uuid, idsNow[i]);
                    }
                }
            }
            hydrated.put(uuid, idsNow);
        }
    }

    private void hydrateSnapshot(UUID uuid, String id) {
        SoilLayer layer = core.armorData(id);
        try {
            sendToPlayer(uuid, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ArmorData(id, layer == null ? EMPTY_LAYER : layer)));
        } catch (java.io.IOException ex) {
            logWarn("Cannot hydrate armor", ex);
        }
    }

    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        EntityPlayerMP p = player(uuid);
        if (real(p)) DirtyShoeNetwork.sendToPlayer(p, payload);
    }

    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        joined.remove(uuid);
        hydrated.remove(uuid);
        EntityPlayerMP p = player(uuid);
        if (p != null && p.connection != null) p.connection.disconnect(new TextComponentString(reason));
    }

    @Override
    public boolean isMultiplayer() { return !server.isSinglePlayer() || isLanPublished(); }

    private boolean isLanPublished() {
        if (getPublicMethod == null) return false;
        try { return Boolean.TRUE.equals(getPublicMethod.invoke(server)); }
        catch (ReflectiveOperationException ignored) { return false; }
    }

    @Override
    public boolean hasOpPermission(UUID uuid) {
        EntityPlayerMP p = player(uuid);
        if (!real(p)) return false;
        return (server.isSinglePlayer() && p.getName() != null && p.getName().equalsIgnoreCase(server.getServerOwner()))
            || p.canUseCommand(2, "dirtyshoe");
    }

    @Override
    public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        EntityPlayerMP p = player(uuid);
        if (!real(p)) return false;
        Boolean ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext.booleanValue();
        if (PermissionAPI.getPermissionHandler() != DefaultPermissionHandler.INSTANCE) {
            return PermissionAPI.hasPermission(p, perm.node);
        }
        return perm.defaultAllowInMultiplayer;
    }

    @Override
    public boolean isRealPlayer(UUID uuid) { return real(player(uuid)); }

    @Override
    public Collection<UUID> getOnlinePlayers() {
        List<EntityPlayerMP> players = server.getPlayerList().getPlayers();
        List<UUID> result = new ArrayList<UUID>(players.size());
        for (int i = 0, n = players.size(); i < n; i++) {
            EntityPlayerMP p = players.get(i);
            if (real(p)) result.add(p.getUniqueID());
        }
        return result;
    }

    @Override
    public String getDimensionKey(UUID uuid) { EntityPlayerMP p = player(uuid); return p == null ? null : Integer.toString(p.dimension); }

    @Override
    public double[] getPlayerPos(UUID uuid) { EntityPlayerMP p = player(uuid); return p == null ? null : new double[] { p.posX, p.posY, p.posZ }; }

    @Override
    public String[] getEquippedArmorIds(UUID uuid) {
        EntityPlayerMP player = player(uuid);
        return player == null ? new String[2] : new String[] {
            ArmorIdentity.id(player.getItemStackFromSlot(EntityEquipmentSlot.FEET)),
            ArmorIdentity.id(player.getItemStackFromSlot(EntityEquipmentSlot.LEGS))
        };
    }

    @Override
    public void logInfo(String message) { LOG.info(message); }

    @Override
    public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
