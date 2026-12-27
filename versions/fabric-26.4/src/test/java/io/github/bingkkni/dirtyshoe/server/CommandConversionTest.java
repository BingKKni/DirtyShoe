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
import net.minecraft.commands.Commands;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionSet;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

// 在 26.4 原版命令构造器中验证解析树和补全树均可转换
class CommandConversionTest {
    // 普通单元测试不加载 Fabric 权限混入，只替换已确认由其处理的权限谓词
    private static CommandNode<CommandSourceStack> checkedNode(CommandNode<CommandSourceStack> node) {
        CommandNode<CommandSourceStack> copy;

        assertEquals(PermissionPredicates.custom(context -> false, false).getClass(),
            node.getRequirement().getClass(), node.getName());
        copy = node.createBuilder().requires(PermissionProviderCheck.ALWAYS_PASS.cast()).build();
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            // 根节点和设置节点的直接子命令都需独立校验权限
            copy.addChild(node.getName().equals("dirtyshoe") || node.getName().equals("set") ? checkedNode(child) : child);
        }
        return copy;
    }

    // 将测试用权限树交给原版转换
    private static Commands convert(CommandSelection selection) {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        CommandNode<CommandSourceStack> copy;

        DirtyShoeServerCommands.register(dispatcher, selection);
        copy = checkedNode(dispatcher.getRoot().getChild("dirtyshoe"));
        return new Commands(target -> target.getRoot().addChild(copy));
    }

    // 从转换后的补全树获取匹配输入前缀的候选项
    private static List<String> suggest(Commands commands, SuggestionContext context, String input) {
        return commands.suggestionBox().parse(input, context).computeSuggestions().join().getList()
            .stream().map(Suggestion::getText).toList();
    }

    // 同时覆盖百分号、等级边界、可选等级与三个参数的实际补全
    @ParameterizedTest
    @EnumSource(CommandSelection.class)
    void convertsAndParsesCommandsWithSuggestions(CommandSelection selection) throws CommandSyntaxException {
        Commands commands;
        SuggestionContext context;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // 纯文本和整数参数只需要权限集合，不依赖真实玩家和世界
        context = (SuggestionContext) Proxy.newProxyInstance(getClass().getClassLoader(),
            new Class<?>[]{SuggestionContext.class}, (proxy, method, args) -> {
                if (method.getName().equals("permissions")) return PermissionSet.NO_PERMISSIONS;
                throw new AssertionError(method);
            });
        commands = convert(selection);
        assertEquals("25%", commands.parseBox().parse("dirtyshoe set coverage 25%", context)
            .unpack().getTopContext().getArgument("value", String.class));
        assertEquals(List.of("50%"), suggest(commands, context, "dirtyshoe set concentration 5"));
        assertNotNull(commands.parseBox().parse("dirtyshoe reload", context).unpack());
        assertNotNull(commands.parseBox().parse("dirtyshoe set armorcheck disable", context).unpack());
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
