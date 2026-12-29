package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.suggestion.Suggestion;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

// 在原版启动的 Brigadier 环境中验证重定向补全的权限隔离
class RedirectSuggestionsTest {
    // 重定向前缀不影响参数节点绑定的他人权限
    @Test
    void redirectedTargetSuggestionsKeepBranchPermissions() {
        MinecraftServer server;
        ServerPlayer self;
        ServerPlayer other;
        PlayerList players;
        DirtyShoeServer adapter;
        CommandSourceStack source;
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        List<String> choices;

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
        when(adapter.canUseCommand(self, DirtyPermission.SET_OTHERS)).thenReturn(true);
        source = mock(CommandSourceStack.class, invocation -> switch (invocation.getMethod().getName()) {
            case "getServer" -> server;
            case "getPlayer", "getEntity", "entity" -> self;
            default -> null;
        });
        dispatcher.register(CommandPlatform.literal("dirtyshoe").then(CommandPlatform.literal("set")
            .then(CommandPlatform.literal("armorcheck").then(CommandPlatform.players("targets", DirtyPermission.ARMOR_CHECK_OTHERS)))
            .then(CommandPlatform.literal("effect").then(CommandPlatform.players("targets", DirtyPermission.EFFECT_OTHERS)))
            .then(CommandPlatform.literal("coverage").then(CommandPlatform.players("targets", DirtyPermission.SET_OTHERS)))));
        dispatcher.register(CommandPlatform.literal("execute").then(CommandPlatform.literal("run").redirect(dispatcher.getRoot())));
        try (var adapters = mockStatic(DirtyShoeServer.class)) {
            adapters.when(() -> DirtyShoeServer.get(server)).thenReturn(adapter);
            for (String branch : List.of("armorcheck", "effect", "coverage")) {
                choices = dispatcher.getCompletionSuggestions(dispatcher.parse("execute run dirtyshoe set " + branch + " ", source))
                    .join().getList().stream().map(Suggestion::getText).toList();
                assertTrue(choices.containsAll(List.of("@s", "Self")));
                for (String otherTarget : List.of("@a", "@p", "@r", "Other")) {
                    assertEquals(branch.equals("coverage"), choices.contains(otherTarget));
                }
            }
        }
    }
}

