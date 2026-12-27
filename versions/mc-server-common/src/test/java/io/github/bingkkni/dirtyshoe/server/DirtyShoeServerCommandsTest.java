package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.List;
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
            assertEquals(5, root.getChildren().size());
            for (CommandNode<CommandSourceStack> child : root.getChildren()) {
                assertFalse(child.canUse(null), child.getName());
            }
            assertNotNull(root.getChild("help").getCommand());
            assertNotNull(root.getChild("current").getCommand());
            assertNotNull(root.getChild("set").getChild("armorcheck").getChild("enable"));
            assertNotNull(root.getChild("set").getChild("armorcheck").getChild("disable"));
            assertNotNull(root.getChild("set").getChild("coverage"));
            assertNotNull(root.getChild("set").getChild("concentration"));
            assertNotNull(root.getChild("set").getChild("effect").getChild("wet"));
            assertNotNull(root.getChild("set").getChild("effect").getChild("dry"));
            assertNotNull(root.getChild("reload").getCommand());
            status = root.getChild("status");
            assertNotNull(status);
            assertNotNull(status.getCommand());
        }
        assertEquals("Hello World", DirtyShoeServerCommands.legacy("§aHello §fWorld").getString());
    }

    // 验证所有清除路径、默认等级和隐藏标志
    @Test
    void effectArguments() {
        CommandInput.Effect effect;

        for (String type : List.of("wet", "dry")) {
            for (String args : List.of("clear", "0", "0 1", "60 0", "infinity 0 true")) {
                effect = CommandInput.parseEffect(("set effect " + type + " " + args).split(" "));
                assertEquals(0, effect.level());
                assertTrue(Climate.Manual.valid(0, effect.seconds()));
            }
            assertEquals(new CommandInput.Effect(type.equals("wet"), 255, 60, true),
                CommandInput.parseEffect(("set effect " + type + " 60 255 true").split(" ")));
            assertEquals(1, CommandInput.parseEffect(("set effect " + type + " infinity").split(" ")).level());
        }
    }
}
