package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

// 在各加载器的游戏类路径上验证专用服指令注册边界
class DirtyShoeServerCommandsTest {
    // 集成服不注册同名指令，专用服只提供无参数的状态查询
    @Test
    void onlyDedicatedDispatcherHasReadOnlyStatus() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CommandNode<CommandSourceStack> root;
        CommandNode<CommandSourceStack> status;

        DirtyShoeServerCommands.register(dispatcher, CommandSelection.INTEGRATED);
        assertNull(dispatcher.getRoot().getChild("dirtyshoe"));
        DirtyShoeServerCommands.register(dispatcher, CommandSelection.DEDICATED);
        root = dispatcher.getRoot().getChild("dirtyshoe");
        assertNotNull(root);
        assertFalse(root.canUse(null));
        assertNull(root.getCommand());
        assertEquals(1, root.getChildren().size());
        status = root.getChild("status");
        assertNotNull(status);
        assertNotNull(status.getCommand());
        assertEquals(0, status.getChildren().size());
    }
}
