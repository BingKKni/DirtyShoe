package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.inventory.EquipmentSlotType;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.text.StringTextComponent;
import net.minecraft.world.World;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.world.WorldEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.server.FMLServerStartingEvent;
import net.minecraftforge.fml.event.server.FMLServerStoppingEvent;
import net.minecraftforge.server.permission.DefaultPermissionHandler;
import net.minecraftforge.server.permission.PermissionAPI;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** All state and world IO run on the server thread, including integrated/LAN servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static DirtyShoeServer active;
    private final MinecraftServer server;
    private final DirtyShoeServerCore core;
    private final Set<UUID> joined = new HashSet<UUID>();
    private final Map<UUID, String[]> hydrated = new HashMap<UUID, String[]>();
    private final Map<UUID, Set<String>> coreHydrated = new HashMap<UUID, Set<String>>();
    private final Map<UUID, String> dimensions = new HashMap<UUID, String>();

    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(worldRoot(), this::logWarn));
    }

    private Path worldRoot() { return server.getWorldPath(net.minecraft.world.storage.FolderName.ROOT); }
    public static void start(MinecraftServer server) { stop(); active = new DirtyShoeServer(server); }
    public static void stop() {
        if (active != null) {
            active.core.saveAll();
            active.joined.clear();
            active.hydrated.clear();
            active.coreHydrated.clear();
            active.dimensions.clear();
            active = null;
        }
    }

    @SubscribeEvent public static void starting(FMLServerStartingEvent event) { start(event.getServer()); }
    @SubscribeEvent public static void stopping(FMLServerStoppingEvent event) { stop(); }

    public static void onPayload(ServerPlayerEntity player, byte[] data) {
        if (active == null || !real(player) || data == null) return;
        // A queued pre-death upload must not resurrect skin/climate after LivingDeathEvent.
        if (player.isDeadOrDying() && data.length > 0 && data[0] == 4) return;
        UUID uuid = player.getUUID();
        try {
            DirtyShoeProtocol.Message message = DirtyShoeProtocol.decode(data);
            boolean wasAuth = active.core.isAuthenticated(uuid);
            active.core.onMessage(uuid, message);
            if (!wasAuth && active.core.isAuthenticated(uuid)) {
                active.onRestoreSent(uuid);
            } else if (wasAuth && active.core.isAuthenticated(uuid) && message instanceof DirtyShoeProtocol.SyncSelf) {
                active.syncEquippedHydration(uuid, false);
            }
        } catch (IOException | RuntimeException ex) {
            LOG.warn("Invalid DirtyShoe packet from " + uuid, ex);
        }
    }

    public static void onFinalPlayerSync(UUID uuid, byte[] data) {
        if (active != null && uuid != null && data != null) {
            active.core.onFinalPlayerSync(uuid, data);
        }
    }

    private static boolean real(ServerPlayerEntity player) {
        if (player == null || player instanceof FakePlayer) return false;
        if (player.connection == null || player.connection.connection == null) return false;
        if (!player.connection.connection.isConnected() || player.connection.connection.getRemoteAddress() == null) return false;
        String clsName = player.getClass().getName().toLowerCase(Locale.ROOT);
        return !clsName.contains("fake") && !clsName.contains("npc") && !clsName.contains("citizens");
    }

    private ServerPlayerEntity player(UUID uuid) { return server.getPlayerList().getPlayer(uuid); }

    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (active != null && event.getPlayer() instanceof ServerPlayerEntity) active.join((ServerPlayerEntity) event.getPlayer());
    }

    private void join(ServerPlayerEntity player) {
        if (!real(player)) return;
        UUID uuid = player.getUUID();
        if (joined.add(uuid)) {
            ensureIds();
            dimensions.put(uuid, getDimensionKey(uuid));
            core.onPlayerJoin(uuid);
        }
    }

    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (active == null || !(event.getPlayer() instanceof ServerPlayerEntity) || event.getPlayer() instanceof FakePlayer) return;
        UUID uuid = event.getPlayer().getUUID();
        if (!active.joined.remove(uuid)) return;
        active.hydrated.remove(uuid);
        active.coreHydrated.remove(uuid);
        active.dimensions.remove(uuid);
        active.core.onPlayerLogout(uuid);
    }

    @SubscribeEvent public static void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (active == null || event.isEndConquered() || !(event.getPlayer() instanceof ServerPlayerEntity)) return;
        ServerPlayerEntity player = (ServerPlayerEntity) event.getPlayer();
        if (!real(player)) return;
        UUID uuid = player.getUUID();
        active.ensureIds();
        active.dimensions.put(uuid, active.getDimensionKey(uuid));
        active.core.onPlayerRespawn(uuid);
        if (active.core.isAuthenticated(uuid)) active.onRestoreSent(uuid);
    }

    @SubscribeEvent public static void death(LivingDeathEvent event) {
        if (active != null && event.getEntityLiving() instanceof ServerPlayerEntity) {
            ServerPlayerEntity player = (ServerPlayerEntity) event.getEntityLiving();
            if (real(player)) active.core.onPlayerDeath(player.getUUID());
        }
    }

    @SubscribeEvent public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (active != null && event.getPlayer() instanceof ServerPlayerEntity) {
            ServerPlayerEntity player = (ServerPlayerEntity) event.getPlayer();
            if (real(player)) {
                UUID uuid = player.getUUID();
                String dim = active.getDimensionKey(uuid);
                String old = active.dimensions.put(uuid, dim);
                if (!Objects.equals(old, dim)) active.core.onDimensionChanged(uuid);
            }
        }
    }

    @SubscribeEvent public static void save(WorldEvent.Save event) {
        if (active != null && event.getWorld() instanceof World) {
            World world = (World) event.getWorld();
            if (!world.isClientSide() && World.OVERWORLD.equals(world.dimension())) {
                active.core.saveDirty();
            }
        }
    }

    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (active == null || event.phase != TickEvent.Phase.END) return;
        active.tickServer();
    }

    private void ensureIds() {
        Set<String> ids = new HashSet<String>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<ItemStack, Boolean>());
        for (ServerPlayerEntity player : server.getPlayerList().getPlayers()) {
            if (!real(player)) continue;
            boolean changed = false;
            // Equipped first so inventory aliases cannot overwrite active armor IDs.
            changed |= ensureStackId(player.getItemBySlot(EquipmentSlotType.FEET), ids, visited);
            changed |= ensureStackId(player.getItemBySlot(EquipmentSlotType.LEGS), ids, visited);
            for (int i = 0; i < player.inventory.getContainerSize(); i++) {
                changed |= ensureStackId(player.inventory.getItem(i), ids, visited);
            }
            changed |= ensureStackId(player.inventory.getCarried(), ids, visited);
            if (changed) {
                player.inventory.setChanged();
                player.containerMenu.broadcastChanges();
            }
        }
    }

    private static boolean ensureStackId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        if (!ArmorIdentity.eligible(stack) || !visited.add(stack)) return false;
        String before = ArmorIdentity.id(stack);
        ArmorIdentity.ensureId(stack, ids);
        return !Objects.equals(before, ArmorIdentity.id(stack));
    }

    private void tickServer() {
        ensureIds();
        Set<UUID> onlineNow = new HashSet<UUID>();
        for (ServerPlayerEntity player : server.getPlayerList().getPlayers()) {
            if (!real(player)) continue;
            UUID uuid = player.getUUID();
            onlineNow.add(uuid);
            join(player);
            String dim = getDimensionKey(uuid);
            String oldDim = dimensions.put(uuid, dim);
            if (oldDim != null && !oldDim.equals(dim)) core.onDimensionChanged(uuid);
        }
        if (joined.size() > onlineNow.size()) {
            for (UUID stale : new ArrayList<UUID>(joined)) {
                if (!onlineNow.contains(stale)) {
                    joined.remove(stale);
                    hydrated.remove(stale);
                    coreHydrated.remove(stale);
                    dimensions.remove(stale);
                }
            }
        }
        core.tick();
        for (UUID uuid : onlineNow) {
            if (core.isAuthenticated(uuid)) syncEquippedHydration(uuid, true);
        }
    }

    private void onRestoreSent(UUID uuid) {
        String[] equipped = getEquippedArmorIds(uuid);
        Set<String> ch = coreHydrated.get(uuid);
        if (ch == null) { ch = new HashSet<String>(); coreHydrated.put(uuid, ch); }
        String[] cur = new String[2];
        for (int i = 0; i < 2; i++) {
            String id = equipped[i];
            if (id == null) continue;
            if (core.armorData(id) != null) {
                ch.add(id);
                cur[i] = id;
            } else if (hydrateSnapshot(uuid, id)) {
                cur[i] = id;
            }
        }
        hydrated.put(uuid, cur);
    }

    private void syncEquippedHydration(UUID uuid, boolean afterCoreTick) {
        String[] equipped = getEquippedArmorIds(uuid);
        Set<String> ch = coreHydrated.get(uuid);
        if (ch == null) { ch = new HashSet<String>(); coreHydrated.put(uuid, ch); }
        String[] old = hydrated.get(uuid);
        String[] next = new String[2];
        for (int i = 0; i < 2; i++) {
            String id = equipped[i];
            if (id == null) continue;
            if (old != null && id.equals(old[i])) {
                next[i] = id;
                continue;
            }
            boolean dirtyInCore = core.armorData(id) != null;
            if (dirtyInCore) {
                if (afterCoreTick && ch.add(id)) {
                    next[i] = id;
                    continue;
                }
                if (!afterCoreTick && !ch.contains(id)) {
                    continue;
                }
            }
            if (hydrateSnapshot(uuid, id)) {
                next[i] = id;
            }
        }
        hydrated.put(uuid, next);
    }

    private boolean hydrateSnapshot(UUID uuid, String id) {
        if (!canSend(uuid)) return false;
        SoilLayer layer = core.armorData(id);
        try {
            sendToPlayer(uuid, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ArmorData(id, layer == null ? new SoilLayer() : layer)));
            return true;
        } catch (IOException | RuntimeException ex) {
            logWarn("Cannot hydrate armor", ex);
            return false;
        }
    }

    @Override public boolean canSend(UUID uuid) {
        ServerPlayerEntity p = player(uuid);
        return real(p) && DirtyShoeNetwork.available(p.connection.connection);
    }

    @Override public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayerEntity p = player(uuid);
        if (!real(p) || !DirtyShoeNetwork.available(p.connection.connection)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        DirtyShoeNetwork.sendToPlayer(p, payload);
    }

    @Override public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayerEntity p = player(uuid);
        if (real(p)) p.connection.disconnect(new StringTextComponent(reason));
    }

    @Override public boolean isMultiplayer() { return server.isDedicatedServer() || server.isPublished(); }

    @Override public boolean hasOpPermission(UUID uuid) {
        ServerPlayerEntity p = player(uuid);
        return real(p) && (server.isSingleplayerOwner(p.getGameProfile()) || p.hasPermissions(2));
    }

    @Override public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        ServerPlayerEntity p = player(uuid);
        if (!real(p)) return false;
        Boolean ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext.booleanValue();
        if (PermissionAPI.getPermissionHandler() != DefaultPermissionHandler.INSTANCE) {
            return PermissionAPI.hasPermission(p, perm.node);
        }
        return perm.defaultAllowInMultiplayer;
    }

    @Override public boolean isRealPlayer(UUID uuid) { return real(player(uuid)); }

    @Override public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<UUID>();
        for (ServerPlayerEntity p : server.getPlayerList().getPlayers()) if (real(p)) result.add(p.getUUID());
        return result;
    }

    @Override public String getDimensionKey(UUID uuid) {
        ServerPlayerEntity p = player(uuid);
        return p == null ? null : p.level.dimension().location().toString();
    }

    @Override public double[] getPlayerPos(UUID uuid) {
        ServerPlayerEntity p = player(uuid);
        return p == null ? null : new double[] { p.getX(), p.getY(), p.getZ() };
    }

    @Override public String[] getEquippedArmorIds(UUID uuid) {
        ServerPlayerEntity p = player(uuid);
        return p == null ? new String[2] : new String[] {
            ArmorIdentity.id(p.getItemBySlot(EquipmentSlotType.FEET)),
            ArmorIdentity.id(p.getItemBySlot(EquipmentSlotType.LEGS))
        };
    }

    @Override public void logInfo(String message) { LOG.info(message); }
    @Override public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
