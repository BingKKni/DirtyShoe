package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.RootCommandNode;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.List;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.lang.reflect.Modifier;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands.CommandSelection;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在各加载器的游戏类路径上验证服务端全环境指令树结构与权限守卫
class DirtyShoeServerCommandsTest {
    // 客户端解码后的参数只能在本模组目标位置放行选择器
    @Test
    void decodedSelectorsStayWithinDirtyShoeTargets() {
        RootCommandNode<CommandSourceStack> root = new RootCommandNode<>();
        Object decoded;
        StringReader reader;

        for (String branch : List.of("armorcheck", "coverage", "concentration", "effect")) {
            root.addChild(CommandPlatform.literal("dirtyshoe").then(CommandPlatform.literal("set")
                .then(CommandPlatform.literal(branch).then(CommandPlatform.word("targets", List.of())))).build());
        }
        decoded = CommandPlatform.unwrapTargetsArgument(((ArgumentCommandNode<?, ?>) root.getChild("dirtyshoe")
            .getChild("set").getChild("coverage").getChild("targets")).getType());
        DirtyShoeServerCommands.registerDecodedTargets(root);

        for (String prefix : List.of("dirtyshoe set armorcheck ", "/dirtyshoe set coverage ", "dirtyshoe set concentration ",
                "dirtyshoe:dirtyshoe set effect ")) {
            reader = new StringReader(prefix + "@s");
            reader.setCursor(prefix.length());
            assertTrue(DirtyShoeServerCommands.allowsTargetSelectors(decoded, reader));
        }
        for (String prefix : List.of("other set coverage ", "dirtyshoe2 set effect ", "other:dirtyshoe set effect ",
                "dirtyshoe current ", "dirtyshoe set unknown ", "dirtyshoe set effect wet ")) {
            reader = new StringReader(prefix + "@s");
            reader.setCursor(prefix.length());
            assertFalse(DirtyShoeServerCommands.allowsTargetSelectors(decoded, reader));
        }
    }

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
            assertNotNull(root.getChild("set").getChild("armorcheck").getChild("default"));
            assertNotNull(root.getChild("set").getChild("armorcheck").getChild("targets").getChild("default"));
            assertNotNull(root.getChild("set").getChild("coverage").getChild("targets").getChild("value"));
            assertNotNull(root.getChild("set").getChild("concentration").getChild("targets").getChild("value"));
            assertNotNull(root.getChild("set").getChild("effect").getChild("targets").getChild("wet"));
            assertNotNull(root.getChild("set").getChild("effect").getChild("targets").getChild("dry"));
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
    // 从实际命令树确认各目标节点捕获独立权限，重定向无需重新解析输入
    @Test
    void targetNodesCaptureTheirOwnOthersPermission() throws IllegalAccessException {
        boolean bound;
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        ArgumentCommandNode<?, ?> targets;
        ArrayDeque<Object> pending = new ArrayDeque<>();
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Object provider;
        Object captured;
        DirtyPermission expected;

        DirtyShoeServerCommands.register(dispatcher, CommandSelection.DEDICATED);
        for (String branch : List.of("armorcheck", "effect", "coverage", "concentration")) {
            targets = (ArgumentCommandNode<?, ?>) dispatcher.getRoot().getChild("dirtyshoe").getChild("set").getChild(branch).getChild("targets");
            expected = switch (branch) {
                case "armorcheck" -> DirtyPermission.ARMOR_CHECK_OTHERS;
                case "effect" -> DirtyPermission.EFFECT_OTHERS;
                default -> DirtyPermission.SET_OTHERS;
            };
            bound = false;
            pending.add(targets.getCustomSuggestions());
            seen.clear();
            while (!pending.isEmpty()) {
                provider = pending.remove();
                if (!seen.add(provider)) continue;
                for (var field : provider.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive() || !field.trySetAccessible()) continue;
                    captured = field.get(provider);
                    if (captured == expected) bound = true;
                    else if (captured != null && !captured.getClass().isEnum() && !captured.getClass().getName().startsWith("java.")) pending.add(captured);
                }
            }
            assertTrue(bound, branch);
        }
    }
}
