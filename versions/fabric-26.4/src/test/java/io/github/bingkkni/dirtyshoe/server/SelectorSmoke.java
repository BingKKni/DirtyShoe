package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import java.lang.reflect.Proxy;
import java.util.List;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.Commands.CommandSelection;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.PermissionSet;

// 由独立测试模组在真实专用服上验证已应用的选择器混入
public final class SelectorSmoke implements ModInitializer {
    // 保留原版可转换节点，仅移除依赖在线玩家的分支权限
    private static CommandNode<CommandSourceStack> open(CommandNode<CommandSourceStack> node) {
        CommandNode<CommandSourceStack> copy = node.createBuilder().requires(PermissionProviderCheck.ALWAYS_PASS.cast()).build();

        for (CommandNode<CommandSourceStack> child : node.getChildren()) copy.addChild(open(child));
        return copy;
    }

    // 使用明确禁止原版选择器的上下文，确认目标参数分支真实解析成功
    private static void verify() throws CommandSyntaxException {
        boolean rejected = false;
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        Commands commands;
        SuggestionContext context = (SuggestionContext) Proxy.newProxyInstance(SelectorSmoke.class.getClassLoader(),
            new Class<?>[]{SuggestionContext.class}, (proxy, method, args) -> switch (method.getName()) {
                case "allowsSelectors" -> false;
                case "permissions" -> PermissionSet.NO_PERMISSIONS;
                case "onlinePlayerNames" -> List.of();
                case "server", "entity" -> null;
                default -> throw new AssertionError(method);
            });

        DirtyShoeServerCommands.register(dispatcher, CommandSelection.DEDICATED);
        commands = new Commands(target -> target.getRoot().addChild(open(dispatcher.getRoot().getChild("dirtyshoe"))));
        for (String input : List.of("set armorcheck @s default", "set effect @p wet 30", "set coverage @a 50%", "set concentration @r 45%")) {
            if (commands.parseBox().parse("dirtyshoe " + input, context).unpack().getTopContext().getArgument("targets", EntitySelector.class) == null) {
                throw new AssertionError(input);
            }
        }
        try {
            SerializableArgument.unwrapOrThrow(EntityArgument.players()).parse(new StringReader("@a"), context);
        } catch (CommandSyntaxException expected) {
            rejected = true;
        }
        if (!rejected) throw new AssertionError("Unrelated vanilla selectors were enabled");
    }

    // 完成断言后停止临时测试服，失败由服务端异常日志明确记录
    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            try {
                verify();
                System.out.println("DIRTYSHOE_SELECTOR_SMOKE_PASS");
            } catch (CommandSyntaxException error) {
                throw new AssertionError(error);
            } finally {
                server.halt(false);
            }
        });
    }
}
