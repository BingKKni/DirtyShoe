package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在各加载器的游戏类路径上验证服务端全环境指令树结构与权限守卫
class DirtyShoeServerCommandsTest {
    // 集成服与专用服均注册完整子命令，且 status 仅限控制台执行
    @Test
    void integratedAndDedicatedRegisterFullCommandTree() {
        CommandDispatcher<CommandSourceStack> dispatcher;
        CommandNode<CommandSourceStack> root;
        CommandNode<CommandSourceStack> status;

        for (CommandSelection selection : new CommandSelection[]{CommandSelection.INTEGRATED, CommandSelection.DEDICATED}) {
            dispatcher = new CommandDispatcher<>();
            DirtyShoeServerCommands.register(dispatcher, selection);
            root = dispatcher.getRoot().getChild("dirtyshoe");
            assertNotNull(root);
            assertNotNull(root.getCommand());
            assertFalse(root.canUse(null));
            assertEquals(6, root.getChildren().size());
            assertNotNull(root.getChild("help"));
            assertNotNull(root.getChild("current"));
            assertNotNull(root.getChild("armorcheck").getChild("enable"));
            assertNotNull(root.getChild("armorcheck").getChild("disable"));
            assertNotNull(root.getChild("set").getChild("coverage"));
            assertNotNull(root.getChild("set").getChild("concentration"));
            assertNotNull(root.getChild("effect").getChild("wet"));
            assertNotNull(root.getChild("effect").getChild("dry"));
            status = root.getChild("status");
            assertNotNull(status);
            assertFalse(status.canUse(null));
            assertNotNull(status.getCommand());
        }
        assertTrue(DirtyShoeServerCommands.legacy("§aHello §fWorld").getString().equals("Hello World"));
    }
}
