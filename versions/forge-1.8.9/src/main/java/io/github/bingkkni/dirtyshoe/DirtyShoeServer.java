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
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.gameevent.PlayerEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;

/** All state and world IO run on the server thread, including integrated/LAN servers. */
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static DirtyShoeServer active;
    // Forge 1.8.9's EventBus does not support Class/static subscribers.
    public static final class Events {
        @SubscribeEvent public void login(PlayerEvent.PlayerLoggedInEvent event) { DirtyShoeServer.login(event); }
        @SubscribeEvent public void logout(PlayerEvent.PlayerLoggedOutEvent event) { DirtyShoeServer.logout(event); }
        @SubscribeEvent public void death(LivingDeathEvent event) { DirtyShoeServer.death(event); }
        @SubscribeEvent public void dimension(PlayerEvent.PlayerChangedDimensionEvent event) { DirtyShoeServer.dimension(event); }
        @SubscribeEvent public void save(WorldEvent.Save event) { DirtyShoeServer.save(event); }
        @SubscribeEvent public void tick(TickEvent.ServerTickEvent event) { DirtyShoeServer.tick(event); }
    }
    private final MinecraftServer server;
    private final DirtyShoeServerCore core;
    private final Set<UUID> joined = new HashSet<UUID>();
    private final Map<UUID, String[]> hydrated = new HashMap<UUID, String[]>();
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        core = new DirtyShoeServerCore(this, new WorldDirtyStorage(worldRoot(), this::logWarn));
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
        if (active == null || !real(player)) return;
        UUID uuid = player.getUniqueID();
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
    private static boolean real(EntityPlayerMP player) { return player != null && !(player instanceof FakePlayer) && player.playerNetServerHandler != null; }
    private EntityPlayerMP player(UUID uuid) { return server.getConfigurationManager().getPlayerByUUID(uuid); }
    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (active != null && event.player instanceof EntityPlayerMP) active.join((EntityPlayerMP) event.player);
    }
    private void join(EntityPlayerMP player) {
        if (real(player) && joined.add(player.getUniqueID())) core.onPlayerJoin(player.getUniqueID());
    }
    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (active == null || !(event.player instanceof EntityPlayerMP) || !real((EntityPlayerMP) event.player)) return;
        UUID uuid = event.player.getUniqueID(); active.joined.remove(uuid); active.hydrated.remove(uuid); active.core.onPlayerLogout(uuid);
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
        if (active != null && !event.world.isRemote) active.core.saveAll();
    }
    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (active == null || event.phase != TickEvent.Phase.END) return;
        active.tickServer();
    }
    private void tickServer() {
        Set<String> ids = new HashSet<String>();
        for (EntityPlayerMP player : server.getConfigurationManager().playerEntityList) {
            if (!real(player)) continue;
            Set<ItemStack> objects = Collections.newSetFromMap(new IdentityHashMap<ItemStack, Boolean>());
            List<ItemStack> stacks = new ArrayList<ItemStack>();
            stacks.add(player.getCurrentArmor(0)); stacks.add(player.getCurrentArmor(1));
            for (int i = 0; i < player.inventory.getSizeInventory(); i++) stacks.add(player.inventory.getStackInSlot(i));
            for (ItemStack stack : stacks) if (stack != null && objects.add(stack)) {
                String before = ArmorIdentity.id(stack); ArmorIdentity.ensureId(stack, ids);
                if (!Objects.equals(before, ArmorIdentity.id(stack))) player.inventory.markDirty();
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
    @Override public void sendToPlayer(UUID uuid, byte[] payload) { EntityPlayerMP p = player(uuid); if (real(p)) DirtyShoeNetwork.sendToPlayer(p, payload); }
    @Override public void disconnectPlayer(UUID uuid, String reason) {
        EntityPlayerMP p = player(uuid); if (real(p)) p.playerNetServerHandler.kickPlayerFromServer(reason);
    }
    @Override public boolean isMultiplayer() { return !server.isSinglePlayer() || isLanPublished(); }
    private boolean isLanPublished() {
        for (String method : new String[] {"getPublic", "func_71344_c"}) {
            try { return Boolean.TRUE.equals(server.getClass().getMethod(method).invoke(server)); }
            catch (ReflectiveOperationException ignored) {}
        }
        return false;
    }
    @Override public boolean hasOpPermission(UUID uuid) { EntityPlayerMP p = player(uuid); return real(p) && p.canCommandSenderUseCommand(2, "dirtyshoe"); }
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
