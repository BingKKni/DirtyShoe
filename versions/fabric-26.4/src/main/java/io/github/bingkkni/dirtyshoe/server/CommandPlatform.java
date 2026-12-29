package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.SerializableArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.arguments.selector.EntitySelector;
import net.minecraft.commands.suggestions.SuggestLiteralString;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.server.level.ServerPlayer;

// 26.4 拆分解析树与补全树时需要可转换的权限、参数和补全器
final class CommandPlatform {
    // 本模组独占的原版参数常量
    private static final class Const {
        private static final ArgumentType<EntitySelector> TARGETS = EntityArgument.players(); // 本模组目标节点独占的原版参数实例

        private Const() {}
    }

    private CommandPlatform() {}

    // 仅识别本模组注册的原版参数，避免改变其他指令的选择器授权
    static boolean ownsTargetsArgument(Object argument) {
        return argument == SerializableArgument.unwrapOrThrow(Const.TARGETS);
    }

    // 提取命令树实际解析的参数，现代包装器不参与身份判断
    static Object unwrapTargetsArgument(ArgumentType<?> argument) {
        return SerializableArgument.unwrapOrThrow(argument);
    }

    // 使用原版玩家选择器参数并保留原版玩家名补全
    static RequiredArgumentBuilder<CommandSourceStack, ?> players(String name, DirtyPermission othersPermission) {
        return Commands.argument(name, Const.TARGETS).suggests(SuggestionProviders.serverOnly((server, context, builder) -> {
            for (String choice : DirtyShoeServerCommands.targetSuggestions(server,
                    context.getSource().entity() instanceof ServerPlayer player ? player : null, othersPermission)) {
                if (choice.startsWith(builder.getRemaining())) builder.suggest(choice);
            }
            return builder.buildFuture();
        }));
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
        return builder.requires(PermissionPredicates.custom(context -> check.test(context.get(PermissionContext.COMMAND_SOURCE_STACK)), false));
    }

    // 使用原版布尔参数校验隐藏标志并提供补全
    static RequiredArgumentBuilder<CommandSourceStack, Boolean> hideParticles() {
        return Commands.argument("hideParticles", BooleanArgument.bool());
    }

    // 保留原版字面量节点的默认权限检查，供命令树转换器识别
    static LiteralArgumentBuilder<CommandSourceStack> literal(String name) {
        return Commands.literal(name);
    }

    // 两棵树均从 Fabric 权限上下文取回原始指令栈，缺失来源时拒绝访问
    static LiteralArgumentBuilder<CommandSourceStack> guarded(String name, Predicate<CommandSourceStack> check) {
        return literal(name).requires(PermissionPredicates.custom(context ->
            check.test(context.get(PermissionContext.COMMAND_SOURCE_STACK)), false));
    }

    // 使用可序列化的剩余文本参数和百分比补全
    static RequiredArgumentBuilder<CommandSourceStack, String> greedyString(String name, List<String> choices) {
        return Commands.argument(name, StringArgument.greedyString()).suggests(new SuggestLiteralString(choices).toBrigadier());
    }

    // 使用可序列化的单词参数和时长补全
    static RequiredArgumentBuilder<CommandSourceStack, String> word(String name, List<String> choices) {
        return Commands.argument(name, StringArgument.word()).suggests(new SuggestLiteralString(choices).toBrigadier());
    }

    // 保留原版整数范围校验，将等级候选作为文本随命令树下发
    static RequiredArgumentBuilder<CommandSourceStack, Integer> integer(String name, int min, int max, List<Integer> choices) {
        return Commands.argument(name, IntegerArgument.integer(min, max))
            .suggests(new SuggestLiteralString(choices.stream().map(String::valueOf).toList()).toBrigadier());
    }
}
