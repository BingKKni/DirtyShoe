package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.WorldDirtyStorage;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.server.*;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.*;

/** All callbacks and core accesses run on the server thread, including integrated servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server");
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>();
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = createPermissionNodes();

    private static Map<DirtyPermission, PermissionNode<Boolean>> createPermissionNodes() {
        Map<DirtyPermission, PermissionNode<Boolean>> map = new EnumMap<>(DirtyPermission.class);
        for (DirtyPermission perm : DirtyPermission.values()) {
            map.put(perm, new PermissionNode<>("dirtyshoe", perm.id, PermissionTypes.BOOLEAN,
                (player, id, ctx) -> perm.defaultAllowInMultiplayer || (player != null && player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER))));
        }
        return map;
    }
    private static PermissionNode<Boolean> nodeFor(DirtyPermission perm) { return PERMISSION_NODES.get(perm); }

    private final MinecraftServer server;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn));
    }
    public static void register(IEventBus bus) {
        bus.addListener(PermissionGatherEvent.Nodes.class, event -> {
            for (PermissionNode<Boolean> node : PERMISSION_NODES.values()) event.addNodes(node);
        });
        bus.addListener(ServerStartingEvent.class, event -> start(event.getServer()));
        bus.addListener(ServerStoppingEvent.class, event -> stop(event.getServer()));
        bus.addListener(LevelEvent.Save.class, event -> {
            if (event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) {
                var adapter = get(level.getServer());
                if (adapter != null) adapter.core.saveDirty();
            }
        });
        bus.addListener(PlayerEvent.PlayerLoggedInEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer p) { var a = get(p.level().getServer()); if (a != null) a.join(p); }
        });
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer p && !(p instanceof FakePlayer)) { var a = get(p.level().getServer()); if (a != null) a.leave(p); }
        });
        bus.addListener(PlayerEvent.PlayerRespawnEvent.class, event -> {
            if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer p) { var a = get(p.level().getServer()); if (a != null) a.respawn(p); }
        });
        bus.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                UUID uuid = p.getUUID();
                if (a != null && a.isRealPlayer(uuid)) {
                    a.dimensions.put(uuid, a.getDimensionKey(uuid));
                    a.core.onDimensionChanged(uuid);
                }
            }
        });
        bus.addListener(EventPriority.LOWEST, LivingDeathEvent.class, event -> {
            if (!event.isCanceled() && event.getEntity() instanceof ServerPlayer p) {
                var a = get(p.level().getServer());
                if (a != null && a.isRealPlayer(p.getUUID())) a.core.onPlayerDeath(p.getUUID());
            }
        });
        bus.addListener(ServerTickEvent.Post.class, event -> { var a = get(event.getServer()); if (a != null) a.tick(); });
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
        dimensions.remove(player.getUUID()); core.onPlayerLeave(player.getUUID());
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
        var eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }
    public static String armorId(ItemStack stack) {
        var data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr("dirtyshoe_id", ""));
    }
    private void ensureIds() {
        Set<String> ids = new HashSet<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (var player : server.getPlayerList().getPlayers()) {
            if (!isRealPlayer(player.getUUID())) continue;
            boolean changed = false;
            // Equipped first: an inventory alias must not be mistaken for a duplicate stack.
            for (var slot : new EquipmentSlot[]{EquipmentSlot.FEET, EquipmentSlot.LEGS})
                changed |= ensureId(player.getItemBySlot(slot), ids, visited);
            var inv = player.getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) changed |= ensureId(inv.getItem(i), ids, visited);
            changed |= ensureId(player.containerMenu.getCarried(), ids, visited);
            if (changed) { inv.setChanged(); player.containerMenu.broadcastChanges(); }
        }
    }
    private static boolean ensureId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        if (!eligible(stack) || !visited.add(stack)) return false;
        String id = armorId(stack);
        if (!id.isEmpty() && ids.add(id)) return false;
        String fresh = UUID.randomUUID().toString(); ids.add(fresh);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString("dirtyshoe_id", fresh));
        var updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, fresh);
        return true;
    }
    private ServerPlayer player(UUID uuid) { return server.getPlayerList().getPlayer(uuid); }
    @Override public boolean isRealPlayer(UUID uuid) {
        var p = player(uuid);
        return p != null && !(p instanceof FakePlayer) && p.connection != null && p.connection.getConnection() != null
            && p.connection.isAcceptingMessages() && p.connection.getRemoteAddress() != null
            && !p.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("fake");
    }
    @Override public boolean isMultiplayer() { return server.isDedicatedServer() || server.isPublished(); }
    @Override public boolean hasOpPermission(UUID uuid) {
        var p = player(uuid);
        return p != null && (server.isSingleplayerOwner(p.nameAndId()) || p.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
    }
    @Override public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        var p = player(uuid);
        if (p == null) return false;
        Boolean ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext.booleanValue();
        PermissionNode<Boolean> node = nodeFor(perm);
        return node != null ? Boolean.TRUE.equals(PermissionAPI.getPermission(p, node)) : perm.defaultAllowInMultiplayer;
    }
    @Override public boolean canSend(UUID uuid) {
        var p = player(uuid);
        return isRealPlayer(uuid) && p.connection.hasChannel(DirtyShoePayload.TYPE);
    }
    @Override public void disconnectPlayer(UUID uuid, String reason) {
        var p = player(uuid); if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }
    @Override public void sendToPlayer(UUID uuid, byte[] payload) {
        var p = player(uuid);
        // The core marks an ID hydrated only after a successful transport call.
        if (!isRealPlayer(uuid) || !p.connection.hasChannel(DirtyShoePayload.TYPE))
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        PacketDistributor.sendToPlayer(p, new DirtyShoePayload(payload));
    }
    @Override public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<>();
        for (var p : server.getPlayerList().getPlayers()) if (isRealPlayer(p.getUUID())) result.add(p.getUUID());
        return result;
    }
    @Override public String getDimensionKey(UUID uuid) {
        var p = player(uuid); return p == null ? null : p.level().dimension().identifier().toString();
    }
    @Override public double[] getPlayerPos(UUID uuid) {
        var p = player(uuid); return p == null ? null : new double[]{p.getX(), p.getY(), p.getZ()};
    }
    @Override public String[] getEquippedArmorIds(UUID uuid) {
        var p = player(uuid); if (p == null) return new String[2];
        String[] result = new String[2]; int i = 0;
        for (var slot : new EquipmentSlot[]{EquipmentSlot.FEET, EquipmentSlot.LEGS}) {
            var stack = p.getItemBySlot(slot); String id = eligible(stack) ? armorId(stack) : "";
            result[i++] = id.isEmpty() ? null : id;
        }
        return result;
    }
    @Override public void logInfo(String message) { LOG.info(message); }
    @Override public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
