package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.BooleanArgument;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestLiteralString;

// 26.4 拆分解析树与补全树时需要可转换的权限、参数和补全器
final class CommandPlatform {
    private CommandPlatform() {}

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
