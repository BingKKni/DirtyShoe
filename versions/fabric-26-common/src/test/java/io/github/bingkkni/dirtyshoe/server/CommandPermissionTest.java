package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import java.lang.reflect.Field;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 在可独立引导的游戏环境中验证来源守卫与管理员拒绝优先级
class CommandPermissionTest {
    // 原版服务器类型初始化前先准备全局注册表
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    // 控制台和具权命令方块只打开目标设置，玩家按任意实际节点显示根入口
    @Test
    void rootsAndAdministrativeSourcesFollowPermissions() {
        MinecraftServer server = mock(MinecraftServer.class);
        DirtyShoeServer adapter = mock(DirtyShoeServer.class);
        ServerPlayer player = mock(ServerPlayer.class);
        CommandSourceStack console = mock(CommandSourceStack.class);
        CommandSourceStack block = mock(CommandSourceStack.class);
        CommandSourceStack user = mock(CommandSourceStack.class);

        when(console.getServer()).thenReturn(server);
        when(console.withSource(server)).thenReturn(console);
        when(block.getServer()).thenReturn(server);
        when(user.getServer()).thenReturn(server);
        when(user.getPlayer()).thenReturn(player);
        when(user.getEntity()).thenReturn(player);
        try (var adapters = mockStatic(DirtyShoeServer.class)) {
            adapters.when(() -> DirtyShoeServer.get(server)).thenReturn(adapter);
            assertTrue(DirtyShoeServerCommands.canUseAny(console));
            assertTrue(DirtyShoeServerCommands.canUseSet(console));
            assertTrue(DirtyShoeServerCommands.isConsole(console));
            assertFalse(DirtyShoeServerCommands.canUseAny(block));
            when(adapter.canManageSource(block)).thenReturn(true);
            assertTrue(DirtyShoeServerCommands.canUseSet(block));
            assertTrue(DirtyShoeServerCommands.canUseAny(block));
            assertFalse(DirtyShoeServerCommands.isConsole(block));
            assertFalse(DirtyShoeServerCommands.canUseAny(user));
            when(adapter.canUseCommand(player, DirtyPermission.HELP)).thenReturn(true);
            assertTrue(DirtyShoeServerCommands.canUseAny(user));
            assertFalse(DirtyShoeServerCommands.canUseSet(user));
            when(adapter.canUseCommand(player, DirtyPermission.SET_OTHERS)).thenReturn(true);
            assertTrue(DirtyShoeServerCommands.canUseSet(user));
            assertFalse(DirtyShoeServerCommands.isConsole(user));
        }
    }

    // 多人环境明确拒绝不能被管理员身份短路，单人仍默认放行
    @Test
    void explicitPermissionDecisionPrecedesAdmin() throws ReflectiveOperationException {
        MinecraftServer server = mock(MinecraftServer.class);
        DirtyShoeServer adapter = mock(DirtyShoeServer.class, CALLS_REAL_METHODS);
        ServerPlayer player = mock(ServerPlayer.class);
        ServerLevel level = mock(ServerLevel.class);
        Field serverField = ServerAdapter.class.getDeclaredField("server");

        serverField.setAccessible(true);
        serverField.set(adapter, server);
        when(player.level()).thenReturn(level);
        when(level.getServer()).thenReturn(server);
        doReturn(true).when(adapter).isMultiplayer();
        doReturn(true).when(adapter).isAdmin(player);
        doReturn(false).when(adapter).checkPermission(player, DirtyPermission.HELP);
        assertFalse(adapter.canUseCommand(player, DirtyPermission.HELP));
        verify(adapter).checkPermission(player, DirtyPermission.HELP);
        doReturn(false).when(adapter).isMultiplayer();
        assertTrue(adapter.canUseCommand(player, DirtyPermission.HELP));
    }

}
