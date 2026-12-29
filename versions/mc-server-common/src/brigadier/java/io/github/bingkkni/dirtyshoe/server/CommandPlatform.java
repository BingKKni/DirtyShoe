package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.server.level.ServerPlayer;

// 使用同一棵 Brigadier 指令树解析和补全的版本适配
final class CommandPlatform {
    // 本模组独占的原版参数常量
    private static final class Const {
        private static final ArgumentType<EntitySelector> TARGETS = EntityArgument.players(); // 本模组目标节点独占的原版参数实例

        private Const() {}
    }

    private CommandPlatform() {}

    // 仅识别本模组注册的原版参数，避免改变其他指令的选择器授权
    static boolean ownsTargetsArgument(Object argument) {
        return argument == Const.TARGETS;
    }

    // 提取命令树实际解析的参数，现代包装器不参与身份判断
    static Object unwrapTargetsArgument(ArgumentType<?> argument) {
        return argument;
    }

    // 使用原版玩家选择器参数并保留原版玩家名补全
    static RequiredArgumentBuilder<CommandSourceStack, ?> players(String name, DirtyPermission othersPermission) {
        return RequiredArgumentBuilder.<CommandSourceStack, EntitySelector>argument(name, Const.TARGETS).suggests((context, builder) -> {
            for (String choice : DirtyShoeServerCommands.targetSuggestions(context.getSource().getServer(),
                    context.getSource().getPlayer(), othersPermission)) {
                if (choice.startsWith(builder.getRemaining())) builder.suggest(choice);
            }
            return builder.buildFuture();
        });
    }

    // 由原版选择器解析目标玩家集合
    static Collection<ServerPlayer> getPlayers(CommandContext<CommandSourceStack> context, String name) throws CommandSyntaxException {
        DirtyShoeServer adapter = DirtyShoeServer.get(context.getSource().getServer());

        // 临时来源仅用于选择器求值，执行者与最终授权始终使用原始来源
        return EntityArgument.getPlayers(context.copyFor(adapter.selectorSource(context.getSource())), name);
    }

    // 为参数节点保留可转换的动态权限谓词
    static <T> RequiredArgumentBuilder<CommandSourceStack, T> restrict(RequiredArgumentBuilder<CommandSourceStack, T> builder,
                                                                      Predicate<CommandSourceStack> check) {
        return builder.requires(check);
    }

    // 使用原版布尔参数校验隐藏标志并提供补全
    static RequiredArgumentBuilder<CommandSourceStack, Boolean> hideParticles() {
        return RequiredArgumentBuilder.argument("hideParticles", BoolArgumentType.bool());
    }

    // 构建沿用父级权限的字面量节点
    static LiteralArgumentBuilder<CommandSourceStack> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    // 直接在原始指令栈上检查节点权限
    static LiteralArgumentBuilder<CommandSourceStack> guarded(String name, Predicate<CommandSourceStack> check) {
        return literal(name).requires(check);
    }

    // 读取含百分号的完整参数
    static RequiredArgumentBuilder<CommandSourceStack, String> greedyString(String name, List<String> choices) {
        return RequiredArgumentBuilder.<CommandSourceStack, String>argument(name, StringArgumentType.greedyString())
            .suggests(suggestions(choices));
    }

    // 读取单个时长词元
    static RequiredArgumentBuilder<CommandSourceStack, String> word(String name, List<String> choices) {
        return RequiredArgumentBuilder.<CommandSourceStack, String>argument(name, StringArgumentType.word())
            .suggests(suggestions(choices));
    }

    // 在解析时限制效果等级范围
    static RequiredArgumentBuilder<CommandSourceStack, Integer> integer(String name, int min, int max, List<Integer> choices) {
        return RequiredArgumentBuilder.<CommandSourceStack, Integer>argument(name, IntegerArgumentType.integer(min, max))
            .suggests(suggestions(choices));
    }

    // 按已输入的前缀补全，整数候选保留数值排序
    private static SuggestionProvider<CommandSourceStack> suggestions(List<?> choices) {
        return (ctx, builder) -> {
            for (Object choice : choices) {
                if (!choice.toString().startsWith(builder.getRemaining())) continue;
                if (choice instanceof Integer number) builder.suggest(number);
                else builder.suggest(choice.toString());
            }
            return builder.buildFuture();
        };
    }
}
