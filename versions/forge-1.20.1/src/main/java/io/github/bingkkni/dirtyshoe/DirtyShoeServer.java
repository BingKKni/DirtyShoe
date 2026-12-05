package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.WorldDirtyStorage;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;

/** All callbacks and core accesses run on the server thread, including integrated servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server");
    private static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS};
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>();
    private static final EnumMap<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = new EnumMap<>(DirtyPermission.class);
    static {
        for (DirtyPermission perm : DirtyPermission.values()) {
            final DirtyPermission p = perm;
            PERMISSION_NODES.put(p, new PermissionNode<>(
                "dirtyshoe",
                p.id,
                PermissionTypes.BOOLEAN,
                (player, uuid, ctx) -> p.defaultAllowInMultiplayer
                    || (player != null && (player.server.isSingleplayerOwner(player.getGameProfile()) || player.hasPermissions(2)))
            ));
        }
    }

    private static PermissionNode<Boolean> nodeFor(DirtyPermission perm) {
        return perm == null ? null : PERMISSION_NODES.get(perm);
    }

    private final MinecraftServer server;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Set<String> seenIds = new HashSet<>();
    private final Set<ItemStack> visitedStacks = Collections.newSetFromMap(new IdentityHashMap<>());

    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn));
    }

    public static void register(IEventBus bus) {
        bus.addListener((PermissionGatherEvent.Nodes event) -> {
            for (PermissionNode<Boolean> node : PERMISSION_NODES.values()) {
                event.addNodes(node);
            }
        });
        bus.addListener((ServerStartingEvent event) -> start(event.getServer()));
        bus.addListener((ServerStoppingEvent event) -> stop(event.getServer()));
        bus.addListener((LevelEvent.Save event) -> {
            if (event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD) {
                var adapter = get(level.getServer());
                if (adapter != null) adapter.core.saveDirty();
            }
        });
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                if (a != null) a.join(p);
            }
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer p && !(p instanceof FakePlayer)) {
                var a = get(p.level().getServer());
                if (a != null) a.leave(p);
            }
        });
        bus.addListener((PlayerEvent.PlayerRespawnEvent event) -> {
            if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                if (a != null) a.respawn(p);
            }
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                if (a != null && a.isRealPlayer(p.getUUID())) a.core.onDimensionChanged(p.getUUID());
            }
        });
        bus.addListener((LivingDeathEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                if (a != null && a.isRealPlayer(p.getUUID())) a.core.onPlayerDeath(p.getUUID());
            }
        });
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) {
                var a = get(event.getServer());
                if (a != null) a.tick();
            }
        });
    }

    public static DirtyShoeServer get(MinecraftServer server) { return INSTANCES.get(server); }
    public static void start(MinecraftServer server) { INSTANCES.put(server, new DirtyShoeServer(server)); }
    public static void stop(MinecraftServer server) {
        var adapter = INSTANCES.remove(server);
        if (adapter != null) { adapter.core.saveAll(); adapter.dimensions.clear(); }
    }

    public void join(ServerPlayer player) {
        if (!isRealPlayer(player.getUUID())) return;
        ensureIds();
        dimensions.put(player.getUUID(), getDimensionKey(player.getUUID()));
        core.onPlayerJoin(player.getUUID());
    }

    public void leave(ServerPlayer player) {
        dimensions.remove(player.getUUID());
        core.onPlayerLeave(player.getUUID());
    }

    public void onPayload(ServerPlayer player, byte[] data) {
        // A queued pre-death upload must not resurrect skin/climate after AFTER_DEATH.
        if (player.isDeadOrDying() && data.length > 0 && data[0] == 4) return;
        core.onPayload(player.getUUID(), data);
    }

    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();
        if (!isRealPlayer(uuid) || !core.isAuthenticated(uuid)) return;
        ensureIds();
        core.onPlayerRespawn(uuid);
    }

    public void tick() {
        ensureIds();
        for (UUID uuid : getOnlinePlayers()) {
            String dimension = getDimensionKey(uuid);
            String old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) core.onDimensionChanged(uuid);
        }
        core.tick();
    }

    public static boolean eligible(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.getItem() instanceof ArmorItem armor
            && (armor.getEquipmentSlot() == EquipmentSlot.FEET || armor.getEquipmentSlot() == EquipmentSlot.LEGS);
    }

    private static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return stack != null && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && armor.getEquipmentSlot() == slot;
    }

    public static String armorId(ItemStack stack) {
        var tag = stack.getTag();
        return tag == null ? "" : tag.getString("dirtyshoe_id");
    }

    private void ensureIds() {
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        if (players.isEmpty()) return;
        seenIds.clear();
        visitedStacks.clear();
        boolean[] playerChanged = null;
        // Pass 1: Equipped FEET/LEGS receive IDs and claim priority before inventory duplicates are checked.
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            ServerPlayer player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            for (EquipmentSlot slot : EQUIPPED_SLOTS) {
                ItemStack stack = player.getItemBySlot(slot);
                if (eligibleForSlot(stack, slot) && ensureEquippedId(stack, seenIds, visitedStacks)) {
                    if (playerChanged == null) playerChanged = new boolean[players.size()];
                    playerChanged[pIdx] = true;
                }
            }
        }
        // Pass 2: Never stamp clean unworn inventory items; only deduplicate pre-existing dirtyshoe_id tags.
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            ServerPlayer player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            boolean changed = playerChanged != null && playerChanged[pIdx];
            var inv = player.getInventory();
            int size = inv.getContainerSize();
            for (int i = 0; i < size; i++) {
                changed |= deduplicateExistingId(inv.getItem(i), seenIds, visitedStacks);
            }
            changed |= deduplicateExistingId(player.containerMenu.getCarried(), seenIds, visitedStacks);
            if (changed) {
                inv.setChanged();
                player.containerMenu.broadcastChanges();
            }
        }
        seenIds.clear();
        visitedStacks.clear();
    }

    private static boolean ensureEquippedId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        if (!visited.add(stack)) return false;
        String id = armorId(stack);
        if (!id.isEmpty() && ids.add(id)) return false;
        String fresh = UUID.randomUUID().toString();
        ids.add(fresh);
        stack.getOrCreateTag().putString("dirtyshoe_id", fresh);
        return true;
    }

    private static boolean deduplicateExistingId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        if (!eligible(stack)) return false;
        String id = armorId(stack);
        if (id.isEmpty() || !visited.add(stack) || ids.add(id)) return false;
        String fresh = UUID.randomUUID().toString();
        ids.add(fresh);
        stack.getOrCreateTag().putString("dirtyshoe_id", fresh);
        return true;
    }

    private ServerPlayer player(UUID uuid) { return server.getPlayerList().getPlayer(uuid); }

    @Override public boolean isRealPlayer(UUID uuid) {
        var p = player(uuid);
        return p != null && !(p instanceof FakePlayer) && p.connection != null && p.connection.connection != null
            && p.connection.connection.isConnected() && p.connection.connection.getRemoteAddress() != null
            && !p.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("fake");
    }

    @Override public boolean isMultiplayer() { return server.isDedicatedServer() || server.isPublished(); }

    @Override public boolean hasOpPermission(UUID uuid) {
        var p = player(uuid);
        return p != null && (server.isSingleplayerOwner(p.getGameProfile()) || p.hasPermissions(2));
    }

    @Override public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        var p = player(uuid);
        if (p == null) return false;
        Boolean ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext.booleanValue();
        PermissionNode<Boolean> node = nodeFor(perm);
        if (node != null && PermissionAPI.getActivePermissionHandler() != null) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(p, node));
        }
        return perm.defaultAllowInMultiplayer;
    }

    @Override public boolean canSend(UUID uuid) {
        var p = player(uuid);
        return isRealPlayer(uuid) && DirtyShoeNetwork.available(p.connection.connection);
    }

    @Override public void disconnectPlayer(UUID uuid, String reason) {
        var p = player(uuid);
        if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }

    @Override public void sendToPlayer(UUID uuid, byte[] payload) {
        var p = player(uuid);
        // The core marks an ID hydrated only after a successful transport call.
        if (!isRealPlayer(uuid) || !DirtyShoeNetwork.available(p.connection.connection))
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        DirtyShoeNetwork.sendToPlayer(p, payload);
    }

    @Override public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<>();
        for (var p : server.getPlayerList().getPlayers()) if (isRealPlayer(p.getUUID())) result.add(p.getUUID());
        return result;
    }

    @Override public String getDimensionKey(UUID uuid) {
        var p = player(uuid);
        return p == null ? null : p.level().dimension().location().toString();
    }

    @Override public double[] getPlayerPos(UUID uuid) {
        var p = player(uuid);
        return p == null ? null : new double[]{p.getX(), p.getY(), p.getZ()};
    }

    @Override public String[] getEquippedArmorIds(UUID uuid) {
        var p = player(uuid);
        if (p == null) return new String[2];
        String[] result = new String[2];
        int i = 0;
        for (EquipmentSlot slot : EQUIPPED_SLOTS) {
            var stack = p.getItemBySlot(slot);
            String id = eligibleForSlot(stack, slot) ? armorId(stack) : "";
            result[i++] = id.isEmpty() ? null : id;
        }
        return result;
    }

    @Override public void logInfo(String message) { LOG.info(message); }
    @Override public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
