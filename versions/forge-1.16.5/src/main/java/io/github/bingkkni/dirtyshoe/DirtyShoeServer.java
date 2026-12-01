package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.io.File;
import java.nio.file.Path;
import java.util.*;
import net.minecraft.entity.player.*;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.world.WorldEvent;
import org.apache.logging.log4j.*;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.event.server.*;
import net.minecraft.inventory.EquipmentSlotType;

/** All state and world IO run on the server thread, including integrated/LAN servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static DirtyShoeServer active;
    private final MinecraftServer server;
    private final DirtyShoeServerCore core;
    private final Set<UUID> joined = new HashSet<UUID>();
    private final Map<UUID, String[]> hydrated = new HashMap<UUID, String[]>();
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(worldRoot(), this::logWarn));
    }
    private Path worldRoot() { return server.getWorldPath(net.minecraft.world.storage.FolderName.ROOT); }
    public static void start(MinecraftServer server) { stop(); active = new DirtyShoeServer(server); }
    public static void stop() { if (active != null) { active.core.saveAll(); active = null; } }
    @SubscribeEvent public static void starting(FMLServerStartingEvent event) { start(event.getServer()); }
    @SubscribeEvent public static void stopping(FMLServerStoppingEvent event) { stop(); }
    public static void onPayload(ServerPlayerEntity player, byte[] data) {
        if (active == null || !real(player)) return;
        UUID uuid = player.getUUID();
        try {
            DirtyShoeProtocol.Message message = DirtyShoeProtocol.decode(data);
            if (active.core.isAuthenticated(uuid) && message instanceof DirtyShoeProtocol.SyncSelf) {
                DirtyShoeProtocol.SyncSelf sync = (DirtyShoeProtocol.SyncSelf) message;
                String[] equipped = active.getEquippedArmorIds(uuid);
                String[] supplied = {sync.bootsId, sync.leggingsId};
                for (int i = 0; i < 2; i++) if (equipped[i] != null && !equipped[i].equals(supplied[i])) active.hydrateSnapshot(uuid, equipped[i]);
            }
            active.core.onMessage(uuid, message);
        } catch (java.io.IOException | RuntimeException ex) { LOG.warn("Invalid DirtyShoe packet from " + uuid, ex); }
    }
    private static boolean real(ServerPlayerEntity player) { return player != null && !(player instanceof FakePlayer) && player.connection != null && player.connection.connection != null; }
    private ServerPlayerEntity player(UUID uuid) { return server.getPlayerList().getPlayer(uuid); }
    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (active != null && event.getPlayer() instanceof ServerPlayerEntity) active.join((ServerPlayerEntity) event.getPlayer());
    }
    private void join(ServerPlayerEntity player) {
        if (real(player) && joined.add(player.getUUID())) core.onPlayerJoin(player.getUUID());
    }
    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (active == null || !(event.getPlayer() instanceof ServerPlayerEntity) || !real((ServerPlayerEntity) event.getPlayer())) return;
        UUID uuid = event.getPlayer().getUUID(); active.joined.remove(uuid); active.hydrated.remove(uuid); active.core.onPlayerLogout(uuid);
    }
    @SubscribeEvent public static void death(LivingDeathEvent event) {
        if (active != null && event.getEntityLiving() instanceof ServerPlayerEntity) {
            ServerPlayerEntity player = (ServerPlayerEntity) event.getEntityLiving();
            if (real(player)) active.core.onPlayerDeath(player.getUUID());
        }
    }
    @SubscribeEvent public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (active != null && event.getPlayer() instanceof ServerPlayerEntity && real((ServerPlayerEntity) event.getPlayer())) active.core.onDimensionChanged(event.getPlayer().getUUID());
    }
    @SubscribeEvent public static void save(WorldEvent.Save event) {
        if (active != null && !event.getWorld().isClientSide()) active.core.saveAll();
    }
    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (active == null || event.phase != TickEvent.Phase.END) return;
        active.tickServer();
    }
    private void tickServer() {
        Set<String> ids = new HashSet<String>();
        for (ServerPlayerEntity player : server.getPlayerList().getPlayers()) {
            if (!real(player)) continue;
            Set<ItemStack> objects = Collections.newSetFromMap(new IdentityHashMap<ItemStack, Boolean>());
            List<ItemStack> stacks = new ArrayList<ItemStack>();
            stacks.add(player.getItemBySlot(EquipmentSlotType.FEET)); stacks.add(player.getItemBySlot(EquipmentSlotType.LEGS));
            for (int i = 0; i < player.inventory.getContainerSize(); i++) stacks.add(player.inventory.getItem(i));
            for (ItemStack stack : stacks) if (stack != null && objects.add(stack)) {
                String before = ArmorIdentity.id(stack); ArmorIdentity.ensureId(stack, ids);
                if (!Objects.equals(before, ArmorIdentity.id(stack))) player.inventory.setChanged();
            }
            join(player);
        }
        core.tick();
        // The shared core hydrates stored dirty armor; also acknowledge NEW clean IDs explicitly.
        for (UUID uuid : getOnlinePlayers()) {
            if (!core.isAuthenticated(uuid)) continue;
            String[] idsNow = getEquippedArmorIds(uuid), old = hydrated.get(uuid);
            for (int i = 0; i < 2; i++) if (idsNow[i] != null && (old == null || !Objects.equals(old[i], idsNow[i]))) {
                hydrateSnapshot(uuid, idsNow[i]);
            }
            hydrated.put(uuid, idsNow);
        }
    }
    private void hydrateSnapshot(UUID uuid, String id) {
        SoilLayer layer = core.armorData(id);
        try { sendToPlayer(uuid, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ArmorData(id, layer == null ? new SoilLayer() : layer))); }
        catch (java.io.IOException ex) { logWarn("Cannot hydrate armor", ex); }
    }
    @Override public void sendToPlayer(UUID uuid, byte[] payload) { ServerPlayerEntity p = player(uuid); if (real(p)) DirtyShoeNetwork.sendToPlayer(p, payload); }
    @Override public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayerEntity p = player(uuid); if (real(p)) p.connection.disconnect(new net.minecraft.util.text.StringTextComponent(reason));
    }
    @Override public boolean isMultiplayer() { return server.isDedicatedServer() || server.isPublished(); }
    
    @Override public boolean hasOpPermission(UUID uuid) { ServerPlayerEntity p = player(uuid); return real(p) && p.hasPermissions(2); }
    @Override public boolean isRealPlayer(UUID uuid) { return real(player(uuid)); }
    @Override public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<UUID>();
        for (ServerPlayerEntity p : server.getPlayerList().getPlayers()) if (real(p)) result.add(p.getUUID());
        return result;
    }
    @Override public String getDimensionKey(UUID uuid) { ServerPlayerEntity p = player(uuid); return p == null ? null : p.level.dimension().location().toString(); }
    @Override public double[] getPlayerPos(UUID uuid) { ServerPlayerEntity p = player(uuid); return p == null ? null : new double[] { p.getX(), p.getY(), p.getZ() }; }
    @Override public String[] getEquippedArmorIds(UUID uuid) {
        ServerPlayerEntity player = player(uuid); return player == null ? new String[2] : new String[] { ArmorIdentity.id(player.getItemBySlot(EquipmentSlotType.FEET)), ArmorIdentity.id(player.getItemBySlot(EquipmentSlotType.LEGS)) };
    }
    @Override public void logInfo(String message) { LOG.info(message); }
    @Override public void logWarn(String message, Throwable error) { LOG.warn(message, error); }
}
