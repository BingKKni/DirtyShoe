package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;

// 专用服本地控制台只读查询，不向玩家下发与客户端同名的指令树
public final class DirtyShoeServerCommands {
    private DirtyShoeServerCommands() {}

    // 在专用服创建或重载指令树时注册状态查询
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandSelection selection) {
        if (selection != CommandSelection.DEDICATED) return;
        dispatcher.register(LiteralArgumentBuilder.<CommandSourceStack>literal("dirtyshoe")
            .requires(ConsoleRequirement.consoleOnly())
            .then(LiteralArgumentBuilder.<CommandSourceStack>literal("status")
                .executes(context -> status(context.getSource()))));
    }

    // 仅原始来源就是服务器的指令栈会原样返回，排除玩家、命令方块和远程控制台
    static boolean isConsole(CommandSourceStack source) {
        MinecraftServer server;

        if (source == null || source.getEntity() != null) return false;
        server = source.getServer();

        return server != null && source.withSource(server) == source;
    }

    // 按执行时的服务器实例读取会话数，不触发存档或玩家同步
    private static int status(CommandSourceStack source) {
        DirtyShoeServer adapter;

        // 同名指令合并或重定向后仍需核对实际执行来源
        if (!isConsole(source)) return 0;
        adapter = DirtyShoeServer.get(source.getServer());
        if (adapter == null) {
            source.sendFailure(Component.literal("DirtyShoe server is not running"));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("DirtyShoe: sessions=" + adapter.core.sessionCount()), false);
        return Command.SINGLE_SUCCESS;
    }
}
