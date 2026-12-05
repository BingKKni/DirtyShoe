package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeCodec.*;
import static io.github.bingkkni.dirtyshoe.core.DirtyShoeProtocol.*;
import static io.github.bingkkni.dirtyshoe.core.PluginArmorMemory.SlotType.*;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Java 8 regression checks shared by the three legacy adapters, with no game client bootstrap. */
public class LegacyMultiplayerTest {
    private static SoilLayer dirty() { SoilLayer layer = new SoilLayer(); layer.hit(0, 0x123456, true); return layer; }
    private static Path temp() throws IOException { Path root = Paths.get("build", "test-worlds"); Files.createDirectories(root); return Files.createTempDirectory(root, "world-"); }
    private static final class Bridge implements DirtyShoeServerCore.ServerBridge {
        final UUID id = UUID.randomUUID();
        final List<Message> messages = new ArrayList<Message>();
        boolean real = true, multiplayer = true, op, kicked;
        String[] armor = {"boots", null};
        @Override public void sendToPlayer(UUID id, byte[] data) { try { messages.add(DirtyShoeProtocol.decode(data)); } catch (IOException ex) { throw new AssertionError(ex); } }
        @Override public void disconnectPlayer(UUID id, String reason) { kicked = true; assertTrue(reason.contains("protocol v1")); }
        @Override public boolean isMultiplayer() { return multiplayer; }
        @Override public boolean hasOpPermission(UUID id) { return op; }
        @Override public boolean isRealPlayer(UUID id) { return real; }
        @Override public Collection<UUID> getOnlinePlayers() { return Collections.singleton(id); }
        @Override public String getDimensionKey(UUID id) { return "overworld"; }
        @Override public double[] getPlayerPos(UUID id) { return new double[] {0, 64, 0}; }
        @Override public String[] getEquippedArmorIds(UUID id) { return armor; }
        @Override public void logInfo(String message) {}
        @Override public void logWarn(String message, Throwable error) { throw new AssertionError(message, error); }
    }
    @Test public void helloTimeoutAndFakePlayers() throws Exception {
        Bridge bridge = new Bridge(); DirtyShoeServerCore core = new DirtyShoeServerCore(bridge, new WorldDirtyStorage(temp()));
        core.onPlayerJoin(bridge.id); assertTrue(bridge.messages.get(0) instanceof ServerHello);
        for (int i = 0; i < 99; i++) core.tick(); assertFalse(bridge.kicked);
        core.tick(); assertTrue(bridge.kicked);
        Bridge fake = new Bridge(); fake.real = false;
        core = new DirtyShoeServerCore(fake, new WorldDirtyStorage(temp())); core.onPlayerJoin(fake.id);
        for (int i = 0; i < 110; i++) core.tick(); assertFalse(fake.kicked); assertTrue(fake.messages.isEmpty());
    }
    @Test public void protocolMismatchIsRejected() throws Exception {
        Bridge b = new Bridge(); DirtyShoeServerCore core = new DirtyShoeServerCore(b, new WorldDirtyStorage(temp()));
        core.onPlayerJoin(b.id); core.onMessage(b.id, new ClientHello(2)); assertTrue(b.kicked);
    }
    @Test public void permissionsAreRecheckedAfterLanPublication() throws Exception {
        Bridge b = new Bridge(); b.multiplayer = false;
        DirtyShoeServerCore core = new DirtyShoeServerCore(b, new WorldDirtyStorage(temp()));
        core.onPlayerJoin(b.id); core.onMessage(b.id, new ClientHello(1));
        core.onMessage(b.id, new CommandAction(ACTION_SET_COVERAGE, .5, 0, false));
        assertTrue(((CommandResult) b.messages.get(b.messages.size()-1)).success);
        b.multiplayer = true;
        core.onMessage(b.id, new CommandAction(ACTION_EFFECT_WET, -1, 2, false));
        assertFalse(((CommandResult) b.messages.get(b.messages.size()-1)).success);
        core.onMessage(b.id, new CommandAction(ACTION_ARMOR_CHECK, 0, 0, false));
        assertFalse(((CommandResult) b.messages.get(b.messages.size()-1)).success);
        assertTrue(core.playerData(b.id).armorCheck);
        b.op = true;
        core.onMessage(b.id, new CommandAction(ACTION_ARMOR_CHECK, 0, 0, false));
        assertTrue(((CommandResult) b.messages.get(b.messages.size()-1)).success);
        assertFalse(core.playerData(b.id).armorCheck);
        core.onMessage(b.id, new CommandAction(ACTION_SET_COVERAGE, .5, 0, false));
        assertTrue(((CommandResult) b.messages.get(b.messages.size()-1)).success);
    }
    @Test public void deathAndWorldSavePreserveBoundArmor() throws Exception {
        Path root = temp(); Bridge b = new Bridge(); WorldDirtyStorage storage = new WorldDirtyStorage(root);
        DirtyShoeServerCore core = new DirtyShoeServerCore(b, storage);
        core.onPlayerJoin(b.id); core.onMessage(b.id, new ClientHello(1));
        SoilState soil = new SoilState(0); soil.inner.hit(0, 1, true); Climate climate = new Climate(); climate.wetCommand.set(3, -1);
        core.onMessage(b.id, new SyncSelf(PlayerPersistenceData.capture(soil, climate), "boots", dirty(), null, null));
        core.onPlayerDeath(b.id); core.saveAll();
        assertTrue(storage.loadPlayer(b.id).inner.isEmpty()); assertEquals(0, storage.loadPlayer(b.id).climate.wetManualLevel);
        assertFalse(storage.loadArmor().get("boots").isEmpty());
        assertTrue(Files.exists(root.resolve("dirtyshoe/armor.dat")));
        assertTrue(new WorldDirtyStorage(temp()).loadArmor().isEmpty());
    }
    @Test public void firstUnhydratedUploadCannotEraseAnotherPlayersArmor() throws Exception {
        Path root = temp(); WorldDirtyStorage storage = new WorldDirtyStorage(root);
        storage.saveArmor(Collections.singletonMap("boots", dirty()));
        Bridge b = new Bridge(); b.armor = new String[] {null, null};
        DirtyShoeServerCore core = new DirtyShoeServerCore(b, storage);
        core.onPlayerJoin(b.id); core.onMessage(b.id, new ClientHello(1));
        b.armor = new String[] {"boots", null};
        core.onMessage(b.id, new SyncSelf(PlayerPersistenceData.empty(), "boots", new SoilLayer(), null, null));
        assertFalse(core.armorData("boots").isEmpty());
        assertTrue(b.messages.get(b.messages.size()-1) instanceof ArmorData);
    }
    @Test public void localServerIsolationAndEquippedSignatureRestore() throws Exception {
        ClientLocalStorage store = new ClientLocalStorage(temp()); UUID uuid = UUID.randomUUID();
        store.save("EXAMPLE.org", uuid, new ClientServerPersistenceData(PlayerPersistenceData.empty(), new EquippedArmorSnapshot("one", dirty()), null));
        assertNotNull(store.load("example.ORG:25565", uuid)); assertNull(store.load("other.org", uuid));
        PluginArmorMemory memory = new PluginArmorMemory(); tick(memory, entries("feet", EQUIPPED_FEET, "one"), false, Collections.emptyList(), Collections.emptyList(), 0);
        memory.restoreEquipped(store.load("example.org", uuid).boots, null); assertFalse(memory.equippedBoots().soil.isEmpty());
        tick(memory, entries("feet", EQUIPPED_FEET, "two"), false, Collections.emptyList(), Collections.emptyList(), 0);
        memory.restoreEquipped(store.load("example.org", uuid).boots, null); assertTrue(memory.equippedBoots().soil.isEmpty());
    }
    private static List<PluginArmorMemory.SlotEntry> entries(String slot, PluginArmorMemory.SlotType type, String sig) {
        return Collections.singletonList(new PluginArmorMemory.SlotEntry(slot, type, sig));
    }
    private static void tick(PluginArmorMemory memory, List<PluginArmorMemory.SlotEntry> slots, boolean open,
            List<PluginArmorMemory.WorldDropSnapshot> drops, List<PluginArmorMemory.OtherPlayerPos> others, double x) {
        memory.tick(slots, open, 1, drops, others, x, 0, 0, Collections.singleton(PluginArmorMemory.chunkKey(0, 0)));
    }
    @Test public void containerCloseAndDimensionDiscardNonEquippedMemory() {
        PluginArmorMemory m = new PluginArmorMemory();
        tick(m, entries("feet", EQUIPPED_FEET, "a"), false, Collections.emptyList(), Collections.emptyList(), 0);
        m.equippedBoots().soil.hit(0, 1, true);
        tick(m, entries("box", EXTERNAL_CONTAINER, "a"), true, Collections.emptyList(), Collections.emptyList(), 0);
        tick(m, entries("feet", EQUIPPED_FEET, "a"), true, Collections.emptyList(), Collections.emptyList(), 0);
        assertFalse(m.equippedBoots().soil.isEmpty());
        tick(m, entries("box", EXTERNAL_CONTAINER, "a"), true, Collections.emptyList(), Collections.emptyList(), 0);
        tick(m, Collections.emptyList(), false, Collections.emptyList(), Collections.emptyList(), 0);
        tick(m, entries("feet", EQUIPPED_FEET, "a"), false, Collections.emptyList(), Collections.emptyList(), 0);
        assertTrue(m.equippedBoots().soil.isEmpty());
        m.equippedBoots().soil.hit(0, 1, true); m.onDimensionChanged(); assertFalse(m.equippedBoots().soil.isEmpty());
        tick(m, entries("bag", PLAYER_INVENTORY, "a"), false, Collections.emptyList(), Collections.emptyList(), 0); m.onDimensionChanged();
        tick(m, entries("feet", EQUIPPED_FEET, "a"), false, Collections.emptyList(), Collections.emptyList(), 0); assertTrue(m.equippedBoots().soil.isEmpty());
    }
    @Test public void groundPickupRequiresSelfAndTrackingRange() {
        for (int scenario = 0; scenario < 3; scenario++) {
            PluginArmorMemory m = new PluginArmorMemory();
            tick(m, entries("feet", EQUIPPED_FEET, "a"), false, Collections.emptyList(), Collections.emptyList(), 0); m.equippedBoots().soil.hit(0, 1, true);
            List<PluginArmorMemory.WorldDropSnapshot> drop = Collections.singletonList(new PluginArmorMemory.WorldDropSnapshot(10, "a", 0, 0, 0, 0, 0));
            tick(m, Collections.emptyList(), false, drop, Collections.emptyList(), 0);
            if (scenario == 2) tick(m, Collections.emptyList(), false, drop, Collections.emptyList(), 100);
            List<PluginArmorMemory.OtherPlayerPos> others = scenario == 1 ? Collections.singletonList(new PluginArmorMemory.OtherPlayerPos(0, 0, 0)) : Collections.emptyList();
            tick(m, entries("feet", EQUIPPED_FEET, "a"), false, Collections.emptyList(), others, 0);
            assertEquals(scenario != 0, m.equippedBoots().soil.isEmpty());
        }
    }
    @Test public void commonEntryAndPacketClassesHaveNoClientMinecraftReferences() throws Exception {
        for (String type : Arrays.asList("DirtyShoeMod", "DirtyShoeServer", "DirtyShoeNetwork")) {
            try (InputStream in = getClass().getResourceAsStream(type + ".class")) {
                assertNotNull(in); ByteArrayOutputStream out = new ByteArrayOutputStream(); byte[] block = new byte[4096]; int count;
                while ((count = in.read(block)) != -1) out.write(block, 0, count);
                byte[] bytes = out.toByteArray(); assertEquals(52, (bytes[6] & 255) * 256 + (bytes[7] & 255));
                assertFalse(type, new String(bytes, "ISO-8859-1").contains("net/minecraft/client/"));
            }
        }
    }
}
