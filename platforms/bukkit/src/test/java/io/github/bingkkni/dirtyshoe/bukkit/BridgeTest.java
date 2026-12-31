package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.minecart.CommandMinecart;
import org.bukkit.event.player.PlayerCommandSendEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.yaml.snakeyaml.Yaml;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 用基础服接口和真实共享核心验证适配层
class BridgeTest {
    @TempDir
    Path directory;
    private final UUID id = UUID.randomUUID();
    private final Plugin plugin = mock(Plugin.class);
    private final Player player = mock(Player.class);

    // 从成品资源构造可独立修改的配置
    @BeforeEach
    void setup() throws IOException {
        for (String file : List.of("config.yml", "messages.yml")) {
            try (var input = getClass().getResourceAsStream("/" + file)) {
                Files.copy(input, directory.resolve(file));
            }
        }
        when(plugin.getDataFolder()).thenReturn(directory.toFile());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(id);
        when(player.isOnline()).thenReturn(true);
        when(player.getLocale()).thenReturn("zh_cn");
    }

    // 已生成的主模板跟随客户端语言，管理员覆写与分语言模板保持原文
    @Test
    void upgradeMessages() throws IOException {
        Path main = directory.resolve("messages.yml");
        String key = "dirtyshoe.command.invalid_level";
        Yaml yaml = new Yaml();
        Map<String, String> legacy = Map.of(
            "dirtyshoe.command.invalid_level", "§cLevel must be an integer between 0 and 255.",
            "dirtyshoe.command.invalid_duration", "§cEnter a non-negative whole number of seconds (0 clears the effect) or infinity.",
            "dirtyshoe.command.targets_result", "§fApplied to §a%1$s§f players; skipped §e%2$s§f unavailable/dead, §e%3$s§f without dirt.",
            "dirtyshoe.command.targets_failed", "§cNo players changed; skipped %2$s unavailable/dead, %3$s without dirt.",
            "dirtyshoe.command.save_failed", "§cFailed to save configuration; please check write permissions for plugins/DirtyShoe/config.yml.",
            "dirtyshoe.menu.effect", "Set Wet/Dry (0 to clear)",
            "dirtyshoe.menu.effect_arg", "<seconds|infinity>"
        );
        Map<String, String> messages = yaml.load(Files.readString(main));
        Settings settings;

        messages.putAll(legacy);
        Files.writeString(main, yaml.dump(messages));
        settings = Settings.read(directory);
        assertEquals("follow_client", settings.physics().messageMode);
        for (String locale : List.of("zh_cn", "en_us")) {
            for (String name : legacy.keySet()) {
                assertEquals(ServerI18n.tr(locale, name), settings.messages().format(locale, name), name);
            }
        }
        messages.put(key, legacy.get(key) + "!");
        Files.writeString(main, yaml.dump(messages));
        Files.writeString(Files.createDirectory(directory.resolve("lang")).resolve("zh_cn.yml"), yaml.dump(legacy));
        settings = Settings.read(directory);
        assertEquals(messages.get(key), settings.messages().format("en_us", key));
        assertEquals(legacy.get(key), settings.messages().format("zh_cn", key));
    }

    // 省略动作子项可升级，显式空值在所有层级均非法
    @Test
    void rejectExplicitNulls() throws IOException {
        Path config = directory.resolve("config.yml");

        Files.writeString(config, "actions: {lavaWash: 2}");
        assertEquals(1.0, Settings.read(directory).physics().actions.sprintDirt);
        for (String input : List.of("actions: null", "actions: {sprintDirt: null}", "armorCheck: ~",
                "storage: {type: null}", "redis: {enabled: null}", "dirtyWaterBiomes: [null]", "blocks: {stone: null}")) {
            Files.writeString(config, input);
            assertThrows(IllegalArgumentException.class, () -> Settings.read(directory), input);
        }
    }

    // 插件模板与共享默认翻译逐项一致，旧配置和完整倍率均可加载
    @Test
    void actionSettingsAndMessages() throws IOException {
        Path config = directory.resolve("config.yml");
        Yaml yaml = new Yaml();
        Map<String, Object> values = yaml.load(Files.readString(config));
        Map<String, String> messages = yaml.load(Files.readString(directory.resolve("messages.yml")));
        Settings settings;

        assertEquals(56, messages.size());
        messages.forEach((key, value) -> assertEquals(ServerI18n.tr("en_us", key), value, key));
        settings = Settings.read(directory);
        assertEquals(0.4, settings.physics().dimensionClimate("minecraft:the_end").dry);
        assertEquals(0.65, settings.physics().dimensionClimate("minecraft:the_nether").dry);
        assertEquals(0.005, settings.physics().rain.rainWetGain);
        assertEquals(0.01, settings.physics().rain.thunderWetGain);
        assertEquals(0.75, settings.physics().rain.rainWetCap);
        assertEquals(0.75, settings.physics().rain.thunderWetCap);
        assertEquals(1, settings.physics().actions.fireWash);
        assertEquals(14, ((Map<?, ?>) values.get("actions")).size());
        assertEquals(1.0, Settings.read(directory).physics().actions.waterWalkWash);
        Files.writeString(config, "armorCheck: true\n");
        assertEquals(1.0, Settings.read(directory).physics().actions.sprintDirt);
        Files.writeString(config, "actions: {dryJumpShake: 200, sprintDirt: 0, lavaWash: 1000, fireWash: 777}\n");
        settings = Settings.read(directory);
        assertEquals(200, settings.physics().actions.dryJumpShake);
        assertEquals(0, settings.physics().actions.sprintDirt);
        assertEquals(1000, settings.physics().actions.lavaWash);
        assertEquals(777, settings.physics().actions.fireWash);
        for (String rule : List.of("dryJumpShake: 201", "sprintDirt: -1", "lavaWash: 1001", "fireWash: 1001", "snowWash: '1'", "unknown: 1")) {
            Files.writeString(config, "actions: {" + rule + "}\n");
            assertThrows(IllegalArgumentException.class, () -> Settings.read(directory));
        }
    }

    // 原版选择器与精确名字均交由平台解析，授权必须在整组修改前完成
    @Test
    void selectorsExactNamesAndAdministrativeSources() throws Exception {
        UUID otherId = UUID.randomUUID();
        Player other = mock(Player.class);
        BlockCommandSender block = mock(BlockCommandSender.class);
        CommandMinecart minecart = mock(CommandMinecart.class);
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);
        BukkitBridge bridge;
        Commands commands;

        when(player.getName()).thenReturn("Steve");
        when(other.getName()).thenReturn("Alex");
        when(other.getUniqueId()).thenReturn(otherId);
        when(other.isOnline()).thenReturn(true);
        when(other.getLocale()).thenReturn("en_us");
        when(block.isOp()).thenReturn(true);
        when(minecart.isOp()).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bukkit.when(() -> Bukkit.getPlayer(otherId)).thenReturn(other);
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player, other));
            bukkit.when(() -> Bukkit.getPlayerExact("Alex")).thenReturn(other);
            bukkit.when(() -> Bukkit.selectEntities(player, "@s")).thenReturn(List.of(player));
            bukkit.when(() -> Bukkit.selectEntities(player, "@a[distance=..3]")).thenReturn(List.of(player, other));
            bukkit.when(() -> Bukkit.selectEntities(console, "@r")).thenReturn(List.of(other));
            bukkit.when(() -> Bukkit.selectEntities(block, "@p")).thenReturn(List.of(other));
            bukkit.when(() -> Bukkit.selectEntities(minecart, "@a")).thenReturn(List.of(player, other));
            bukkit.when(() -> Bukkit.selectEntities(player, "@bad")).thenThrow(new IllegalArgumentException());
            bridge = bridge();
            doReturn(new String[2]).when(bridge).getEquippedArmorIds(otherId);
            doReturn(null).when(bridge).samplePlayer(otherId);
            doReturn("world").when(bridge).getDimensionKey(otherId);
            doReturn(new double[3]).when(bridge).getPlayerPos(otherId);
            doReturn(List.of(id, otherId)).when(bridge).getOnlinePlayers();
            bridge.core.onPlayerJoin(otherId);
            commands = new Commands(bridge);
            when(player.hasPermission(DirtyPermission.SET.node)).thenReturn(true);
            commands.onCommand(player, null, "", "set coverage @s 50%".split(" "));
            assertTrue(bridge.core.playerData(id).inner().coverage(index -> true) > 0.4);
            commands.onCommand(player, null, "", "set coverage @a[distance=..3] 100%".split(" "));
            assertEquals(0, bridge.core.playerData(otherId).inner().coverage(index -> true));
            assertTrue(bridge.core.playerData(id).inner().coverage(index -> true) < 0.6);
            assertFalse(commands.onTabComplete(player, null, "", new String[]{"set", "coverage", ""}).contains("@a"));
            when(player.hasPermission(DirtyPermission.SET_OTHERS.node)).thenReturn(true);
            commands.onCommand(player, null, "", "set coverage @a[distance=..3] 100%".split(" "));
            assertEquals(1, bridge.core.playerData(otherId).inner().coverage(index -> true));
            commands.onCommand(player, null, "", "set coverage Alex 50%".split(" "));
            assertTrue(bridge.core.playerData(otherId).inner().coverage(index -> true) < 0.6);
            commands.onCommand(player, null, "", "set coverage Al 100%".split(" "));
            bukkit.verify(() -> Bukkit.getPlayer("Al"), never());
            verify(player).sendMessage(ServerI18n.tr("zh_cn", "dirtyshoe.command.no_targets"));
            commands.onCommand(player, null, "", "set coverage @bad 100%".split(" "));
            verify(player).sendMessage(ServerI18n.tr("zh_cn", "dirtyshoe.command.invalid_syntax"));
            commands.onCommand(console, null, "", "set armorcheck @r default".split(" "));
            assertEquals(SoilState.ArmorOverride.FOLLOW, bridge.core.playerData(otherId).armorOverride());
            commands.onCommand(block, null, "", "set armorcheck @p disable".split(" "));
            assertFalse(bridge.core.playerData(otherId).armorCheck());
            when(block.isPermissionSet(DirtyPermission.ARMOR_CHECK_OTHERS.node)).thenReturn(true);
            when(block.hasPermission(DirtyPermission.ARMOR_CHECK_OTHERS.node)).thenReturn(false);
            commands.onCommand(block, null, "", "set armorcheck @p enable".split(" "));
            assertFalse(bridge.core.playerData(otherId).armorCheck());
            when(block.isPermissionSet(DirtyPermission.ARMOR_CHECK_OTHERS.node)).thenReturn(false);
            when(block.isPermissionSet(DirtyPermission.Const.WILDCARD_NODE)).thenReturn(true);
            when(block.hasPermission(DirtyPermission.Const.WILDCARD_NODE)).thenReturn(false);
            commands.onCommand(block, null, "", "set armorcheck @p enable".split(" "));
            assertFalse(bridge.core.playerData(otherId).armorCheck());
            bukkit.when(() -> Bukkit.getPlayerExact("enable")).thenReturn(other);
            bukkit.when(() -> Bukkit.getPlayerExact("wet")).thenReturn(other);
            commands.onCommand(console, null, "", "set armorcheck enable enable".split(" "));
            assertTrue(bridge.core.playerData(otherId).armorCheck());
            commands.onCommand(console, null, "", "set effect wet wet 30".split(" "));
            assertEquals(30, bridge.core.playerData(otherId).climate().wetManualRemaining());
            assertTrue(commands.onTabComplete(console, null, "", new String[]{"set", "armorcheck", "enable", "dis"}).contains("disable"));
            assertTrue(commands.onTabComplete(console, null, "", new String[]{"set", "effect", "wet", "w"}).contains("wet"));
            assertTrue(commands.onTabComplete(console, null, "", new String[]{"set", "effect", "wet", "wet", "3"}).contains("30"));
            commands.onCommand(minecart, null, "", "set effect @a wet infinity 2 true".split(" "));
            assertEquals(2, bridge.core.playerData(otherId).climate().wetManualLevel());
            assertEquals(2, bridge.core.playerData(id).climate().wetManualLevel());
            assertTrue(commands.onTabComplete(console, null, "", new String[]{"set", "armorcheck", "@r", ""}).contains("default"));
            assertFalse(commands.onTabComplete(console, null, "", new String[]{"set", "armorcheck", ""}).contains("enable"));
        }
    }

    // 精确拒绝优先于管理员与通配符，变更后立刻刷新客户端根命令
    @Test
    void explicitDenialHidesRootAndRefreshesCommands() throws Exception {
        BukkitBridge bridge;
        DirtyShoePlugin listener = mock(DirtyShoePlugin.class, CALLS_REAL_METHODS);
        Field coreField = DirtyShoePlugin.class.getDeclaredField("core");
        PlayerCommandSendEvent event;

        when(player.isOp()).thenReturn(true);
        for (DirtyPermission permission : DirtyPermission.values()) {
            when(player.isPermissionSet(permission.node)).thenReturn(true);
            when(player.hasPermission(permission.node)).thenReturn(false);
        }
        when(player.isPermissionSet(DirtyPermission.Const.WILDCARD_NODE)).thenReturn(true);
        when(player.hasPermission(DirtyPermission.Const.WILDCARD_NODE)).thenReturn(true);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            assertFalse(bridge.hasPermission(id, DirtyPermission.HELP));
            coreField.setAccessible(true);
            coreField.set(listener, bridge.core);
            event = new PlayerCommandSendEvent(player, new HashSet<>(List.of("DIRTYSHOE", "DirtyShoe:DirtyShoe", "dirtyshoe:other", "other:dirtyshoe")));
            listener.commandVisibility(event);
            assertEquals(Set.of("dirtyshoe:other", "other:dirtyshoe"), event.getCommands());
            clearInvocations(player);
            bridge.core.tick();
            verify(player, never()).updateCommands();
            when(player.hasPermission(DirtyPermission.HELP.node)).thenReturn(true);
            bridge.core.tick();
            verify(player).updateCommands();
            event = new PlayerCommandSendEvent(player, new HashSet<>(List.of("dirtyshoe", "dirtyshoe:dirtyshoe")));
            listener.commandVisibility(event);
            assertEquals(2, event.getCommands().size());
            clearInvocations(player);
            assertTrue(bridge.core.commandReload(null));
            verify(player).updateCommands();
            when(player.isPermissionSet(DirtyPermission.HELP.node)).thenReturn(false);
            assertTrue(bridge.hasPermission(id, DirtyPermission.HELP));
            when(player.hasPermission(DirtyPermission.Const.WILDCARD_NODE)).thenReturn(false);
            assertFalse(bridge.hasPermission(id, DirtyPermission.HELP));
        }
    }

    // 覆盖各代潜行模型分界
    @ParameterizedTest
    @CsvSource({"1.20.1-R0.1,true", "1.21,true", "1.21.1,true", "1.21.2,false", "1.21.11,false", "26.1,false"})
    void pivot(String version, boolean legacy) {
        assertEquals(legacy, PlatformApi.legacy(version));
    }

    // 对照客户端读取的插件容器字符串键
    @Test
    void pdc() {
        NamespacedKey key = new NamespacedKey("dirtyshoe", "id");
        PersistentDataContainer values = mock(PersistentDataContainer.class);

        ArmorItems.write(values, id.toString());
        verify(values).set(key, PersistentDataType.STRING, id.toString());
        when(values.has(key, PersistentDataType.STRING)).thenReturn(true);
        when(values.get(key, PersistentDataType.STRING)).thenReturn(id.toString().toUpperCase(), "bad");
        assertEquals(id.toString(), ArmorItems.read(values));
        assertNull(ArmorItems.read(values));
        ArmorItems.write(values, null);
        verify(values).remove(key);
    }

    // 不依赖真实游戏世界，保留核心权限、消息、握手和存档分发
    private BukkitBridge bridge() throws IOException {
        BukkitBridge bridge = spy(new BukkitBridge(plugin, Settings.read(directory)));

        doReturn(new String[2]).when(bridge).getEquippedArmorIds(id);
        doReturn(null).when(bridge).samplePlayer(id);
        doReturn("world").when(bridge).getDimensionKey(id);
        doReturn(new double[3]).when(bridge).getPlayerPos(id);
        doReturn(List.of(id)).when(bridge).getOnlinePlayers();
        bridge.core = new DirtyShoeServerCore(bridge, new WorldDirtyStorage(directory, bridge::logWarn));
        bridge.core.onPlayerJoin(id);
        return bridge;
    }

    // 验证客户端主动握手、通道下行和可视快照
    @Test
    void handshake() throws Exception {
        boolean visual = false;
        BukkitBridge bridge;
        List<byte[]> frames = new ArrayList<>();

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            // 模拟服务端在未注册时静默丢弃下行数据
            doAnswer(call -> {
                if (player.getListeningPluginChannels().contains("dirtyshoe:sync")) frames.add(call.getArgument(2));
                return null;
            }).when(player).sendPluginMessage(eq(plugin), eq("dirtyshoe:sync"), any(byte[].class));
            assertFalse(bridge.canSend(id));
            assertTrue(bridge.usesSkinMaskParts());
            assertFalse(bridge.usesTrackingEvents());
            bridge.core.onPayload(id, DirtyShoeProtocol.encode(new DirtyShoeProtocol.ClientHello(2, SkinMask.capture(new SoilState(1)))));
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            assertTrue(frames.isEmpty());
            when(player.getListeningPluginChannels()).thenReturn(Set.of("dirtyshoe:sync"));
            bridge.resetChannel(player);
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, true);
            assertTrue(bridge.core.isAuthenticated(id));
            for (byte[] bytes : frames) {
                if (DirtyShoeProtocol.decodeServer(bytes) instanceof DirtyShoeProtocol.RemoteVisual packet) {
                    assertEquals(id, packet.playerUuid());
                    visual = true;
                }
            }
            assertTrue(visual);
            frames.clear();
            when(player.getListeningPluginChannels()).thenReturn(Set.of());
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, false);
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            when(player.getListeningPluginChannels()).thenReturn(Set.of("dirtyshoe:sync"));
            bridge.channel(player, DirtyShoeProtocol.Const.CHANNEL_ID, true);
            assertTrue(bridge.core.isAuthenticated(id));
            assertEquals(3, frames.size());
            when(player.hasMetadata("NPC")).thenReturn(true);
            assertFalse(bridge.canSend(id));
        }
    }

    // 覆盖权限隔离、效果变体和参数补全
    @Test
    void commands() throws Exception {
        BukkitBridge bridge;
        Commands commands;

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            commands = new Commands(bridge);
            assertFalse(bridge.core.command(id, "reload"));
            assertFalse(bridge.core.command(id, "set", "coverage", "50%"));
            assertTrue(commands.onTabComplete(player, null, "", new String[]{""}).isEmpty());
            for (DirtyPermission permission : DirtyPermission.values()) when(player.hasPermission(permission.node)).thenReturn(true);
            assertTrue(bridge.core.command(id));
            assertTrue(bridge.core.command(id, "current"));
            assertTrue(bridge.core.command(id, "reload"));
            assertTrue(bridge.core.command(id, "set", "armorcheck", "disable"));
            assertFalse(bridge.core.playerData(id).armorCheck());
            assertTrue(bridge.core.command(id, "set", "coverage", "50%"));
            assertTrue(bridge.core.command(id, "set", "concentration", "90%"));
            assertFalse(bridge.core.command(id, "set", "coverage", "101%"));
            assertEquals(List.of("true", "false"), commands.onTabComplete(player, null, "",
                new String[]{"set", "effect", "wet", "30", "1", ""}));
            assertTrue(commands.onTabComplete(player, null, "", new String[]{"set", "effect", "wet", "30", "256", ""}).isEmpty());
            for (String clear : List.of("clear", "0", "0 1")) {
                commands.onCommand(player, null, "", "set effect wet infinity 3 true".split(" "));
                assertEquals(3, bridge.core.playerData(id).climate().wetManualLevel());
                assertTrue(bridge.core.playerData(id).climate().wetManualHideParticles());
                commands.onCommand(player, null, "", ("set effect wet " + clear).split(" "));
                assertEquals(0, bridge.core.playerData(id).climate().wetManualLevel());
            }
            assertTrue(bridge.core.command(id, "set", "effect", "dry", "60"));
            assertFalse(bridge.core.command(id, "set", "effect", "wet", "30", "256"));
        }
    }

    // 语言切换和任一文件损坏时的快照回退
    @Test
    void reload() throws Exception {
        Path config = directory.resolve("config.yml");
        Path messages = directory.resolve("messages.yml");
        String key = "dirtyshoe.command.denied";
        String input = """
            blockDefaults: {rough: 0.8, smooth: 0.6}
            blockTags: {'#example:floor': 0.4}
            blocks: {'minecraft:stone': 0.1}
            dimensions: {lobby: {wet: 0.5, dry: 0.2}}
            rain: {rainWetGain: 0.02, thunderDirtMultiplier: 3}
            storage: {sync-enabled: false, type: mysql}
            """;
        BukkitBridge bridge;
        Settings settings;
        ServerI18n previous;
        ConsoleCommandSender console = mock(ConsoleCommandSender.class);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            assertEquals(ServerI18n.tr("zh_cn", key), bridge.core.translator(id).tr(key));
            Files.writeString(config, input);
            Files.writeString(messages, key + ": denied");
            Files.writeString(Files.createDirectory(directory.resolve("lang")).resolve("zh_cn.yml"), key + ": 拒绝");
            settings = Settings.read(directory);
            assertEquals("file", settings.database().type());
            assertEquals(0.1, settings.physics().blockFactor("minecraft:stone", List.of("example:floor")));
            assertEquals(0.4, settings.physics().blockFactor("minecraft:iron_block", List.of("example:floor")));
            assertEquals(0.6, settings.physics().blockFactor("minecraft:mud", List.of("dirtyshoe:smooth")));
            assertEquals(0.8, settings.physics().blockFactor("minecraft:tuff", List.of()));
            assertEquals(0.5, settings.physics().dimensionClimate("lobby").wet);
            assertEquals(3, settings.physics().rain.thunderDirtMultiplier);
            assertTrue(bridge.reloadConfig());
            assertEquals("拒绝", bridge.core.translator(id).tr(key));
            Files.writeString(config, input + "messageMode: server_only\nserverLocale: fr_fr\n");
            assertTrue(bridge.reloadConfig());
            assertEquals("denied", bridge.core.translator(id).tr(key));
            new Commands(bridge).onCommand(console, null, "", new String[]{"reload"});
            verify(console).sendMessage(bridge.core.translator(null).tr("dirtyshoe.command.reloaded"));
            previous = bridge.getI18n();
            Files.writeString(messages, key + ": 5");
            assertFalse(bridge.reloadConfig());
            assertSame(previous, bridge.getI18n());
            Files.writeString(messages, "{}");
            for (String invalid : List.of("storage: {typo: true}", "redis: {chnnel: x}", "redis: {uri: 'http://localhost'}",
                    "redis: {uri: 'redis://localhost:99999'}", "redis: {channel: 'bad channel'}")) {
                Files.writeString(config, invalid);
                assertFalse(bridge.reloadConfig());
                assertSame(previous, bridge.getI18n());
            }
            Files.writeString(config, "armorCheck: nope");
            assertFalse(bridge.reloadConfig());
            assertEquals("fr_fr", bridge.getConfig().serverLocale);
            assertSame(previous, bridge.getI18n());
        }
    }

    // 同一玩家重新连接后丢弃旧实体迟到的注册与注销
    @Test
    void staleChannel() throws Exception {
        Player old = mock(Player.class);
        BukkitBridge bridge;
        String channel = DirtyShoeProtocol.Const.CHANNEL_ID;

        when(old.getUniqueId()).thenReturn(id);
        when(old.getListeningPluginChannels()).thenReturn(Set.of(channel));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getBukkitVersion).thenReturn("1.20.1");
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(player);
            bridge = bridge();
            bridge.resetChannel(old);
            assertFalse(bridge.canSend(id));
            bridge.resetChannel(player);
            bridge.core.onMessage(id, new DirtyShoeProtocol.ClientHello(2, null));
            bridge.channel(old, channel, true);
            assertFalse(bridge.core.isAuthenticated(id));
            assertFalse(bridge.canSend(id));
            bridge.channel(player, channel, true);
            assertTrue(bridge.core.isAuthenticated(id));
            bridge.channel(old, channel, false);
            assertTrue(bridge.core.isAuthenticated(id));
            assertTrue(bridge.canSend(id));
        }
    }
}
