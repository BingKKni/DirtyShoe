package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.tree.CommandNode;
import java.lang.reflect.Proxy;
import java.util.List;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.network.chat.Component;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在 26.4 原版命令构造器中验证解析树和补全树均可转换
class CommandConversionTest {
    // 普通单元测试不加载 Fabric 权限混入，只替换已确认由其处理的权限谓词
    private static CommandNode<CommandSourceStack> checkedNode(CommandNode<CommandSourceStack> node) {
        CommandNode<CommandSourceStack> copy;

        copy = (node.getRequirement().getClass() == PermissionPredicates.custom(context -> false, false).getClass()
            ? node.createBuilder().requires(PermissionProviderCheck.ALWAYS_PASS.cast()) : node.createBuilder()).build();
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            // 递归替换全部自定义权限，保留原版可转换谓词
            copy.addChild(checkedNode(child));
        }
        return copy;
    }

    // 将测试用权限树交给原版转换
    private static Commands convert(CommandSelection selection) {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CommandNode<CommandSourceStack> copy;

        DirtyShoeServerCommands.register(dispatcher, selection);
        copy = checkedNode(dispatcher.getRoot().getChild("dirtyshoe"));
        return new Commands(target -> {
            target.getRoot().addChild(copy);
            target.register(CommandPlatform.literal("execute")
                .then(CommandPlatform.literal("run").redirect(target.getRoot())));
        });
    }

    // 从转换后的补全树获取匹配输入前缀的候选项
    private static List<String> suggest(Commands commands, SuggestionContext context, String input) {
        return commands.suggestionBox().parse(input, context).computeSuggestions().join().getList()
            .stream().map(Suggestion::getText).toList();
    }

    // 转换后的补全树按他人节点隔离在线玩家与全局选择器
    @ParameterizedTest
    @EnumSource(CommandSelection.class)
    void targetSuggestionsFollowOthersPermissions(CommandSelection selection) {
        MinecraftServer server;
        ServerPlayer self;
        ServerPlayer other;
        PlayerList players;
        DirtyShoeServer adapter;
        Commands commands;
        SuggestionContext context;
        List<String> candidates;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        server = mock(MinecraftServer.class);
        self = mock(ServerPlayer.class);
        other = mock(ServerPlayer.class);
        players = mock(PlayerList.class);
        adapter = mock(DirtyShoeServer.class);
        when(self.getName()).thenReturn(Component.literal("Self"));
        when(other.getName()).thenReturn(Component.literal("Other"));
        when(server.getPlayerList()).thenReturn(players);
        when(players.getPlayers()).thenReturn(List.of(self, other));
        context = (SuggestionContext) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SuggestionContext.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "permissions" -> PermissionSet.ALL_PERMISSIONS;
                case "allowsSelectors" -> false;
                case "onlinePlayerNames" -> List.of("Self", "Other");
                case "server" -> server;
                case "entity" -> self;
                default -> throw new AssertionError(method);
            });
        commands = convert(selection);
        try (var adapters = mockStatic(DirtyShoeServer.class)) {
            adapters.when(() -> DirtyShoeServer.get(server)).thenReturn(adapter);
            for (DirtyPermission permission : List.of(DirtyPermission.ARMOR_CHECK_OTHERS, DirtyPermission.SET_OTHERS, DirtyPermission.EFFECT_OTHERS)) {
                when(adapter.canUseCommand(self, permission)).thenReturn(false);
            }
            for (String branch : List.of("armorcheck", "coverage", "concentration", "effect")) {
                candidates = suggest(commands, context, "dirtyshoe set " + branch + " ");
                assertTrue(candidates.containsAll(List.of("@s", "Self")));
                assertFalse(candidates.contains("Other"));
                assertFalse(candidates.contains("@a"));
                assertFalse(candidates.contains("@p"));
                assertFalse(candidates.contains("@r"));
            }
            when(adapter.canUseCommand(self, DirtyPermission.SET_OTHERS)).thenReturn(true);
            candidates = suggest(commands, context, "dirtyshoe set coverage ");
            assertTrue(candidates.containsAll(List.of("@a", "@p", "@r", "Other")));
            for (String branch : List.of("armorcheck", "effect")) {
                candidates = suggest(commands, context, "execute run dirtyshoe set " + branch + " ");
                assertTrue(candidates.containsAll(List.of("@s", "Self")));
                assertFalse(candidates.contains("Other"));
                assertFalse(candidates.contains("@a"));
                assertFalse(candidates.contains("@p"));
                assertFalse(candidates.contains("@r"));
            }
        }
    }

    // 同时覆盖百分号、等级边界、可选等级与三个参数的实际补全
    @ParameterizedTest
    @EnumSource(CommandSelection.class)
    void convertsAndParsesCommandsWithSuggestions(CommandSelection selection) throws CommandSyntaxException {
        Commands commands;
        SuggestionContext context;
        MinecraftServer server = mock(MinecraftServer.class);

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 选择器解析与补全使用最小上下文，不依赖真实玩家和世界
        context = (SuggestionContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{SuggestionContext.class}, (proxy, method, args) -> {
                if (method.getName().equals("permissions")) return PermissionSet.ALL_PERMISSIONS;
                if (method.getName().equals("allowsSelectors")) return true;
                if (method.getName().equals("onlinePlayerNames")) return List.of();
                if (method.getName().equals("server")) return server;
                if (method.getName().equals("entity")) return null;
                throw new AssertionError(method);
            });
        commands = convert(selection);
        assertTrue(DirtyShoeServerCommands.ownsTargetsArgument(SerializableArgument.unwrapOrThrow(CommandPlatform.players("targets", DirtyPermission.SET_OTHERS).getType())));
        assertFalse(DirtyShoeServerCommands.ownsTargetsArgument(SerializableArgument.unwrapOrThrow(EntityArgument.players())));
        assertEquals("25%", commands.parseBox().parse("dirtyshoe set coverage 25%", context)
            .unpack().getTopContext().getArgument("value", String.class));
        assertEquals(List.of("50%"), suggest(commands, context, "dirtyshoe set concentration 5"));
        for (String input : List.of("set coverage 50", "set concentration 25.5", "set coverage 50%", "set coverage @a 50%",
                "set armorcheck enable disable", "set armorcheck disable default", "set effect wet wet 30", "set effect dry dry 30")) {
            assertNotNull(commands.parseBox().parse("dirtyshoe " + input, context).unpack().getTopContext().getCommand());
        }
        assertNotNull(commands.parseBox().parse("dirtyshoe reload", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set armorcheck disable", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set armorcheck default", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set armorcheck @s default", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set coverage @a 50%", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set concentration Steve 50%", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set effect @a wet infinity 3 true", context).unpack());
        assertEquals(List.of("default"), suggest(commands, context, "dirtyshoe set armorcheck def"));
        assertEquals(List.of("default"), suggest(commands, context, "dirtyshoe set armorcheck @s def"));
        assertEquals(List.of("50%"), suggest(commands, context, "dirtyshoe set coverage @a 5"));
        for (String effect : List.of("dirtyshoe set effect wet ", "dirtyshoe set effect dry ")) {
            for (String tail : List.of("clear", "0", "0 1", "infinity", "60 0 false")) {
                assertNotNull(commands.parseBox().parse(effect + tail, context).unpack());
            }
            assertNotNull(commands.parseBox().parse(effect + "60 255 true", context).unpack());
            assertThrows(CommandSyntaxException.class, () -> commands.parseBox().parse(effect + "30 -1", context).unpack());
            assertEquals(List.of("255"), suggest(commands, context, effect + "60 25"));
            assertEquals(List.of("infinity"), suggest(commands, context, effect + "inf"));
        }
    }
}
