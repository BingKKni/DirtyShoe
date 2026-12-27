package io.github.bingkkni.dirtyshoe.server;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;

// 使用同一棵 Brigadier 指令树解析和补全的版本适配
final class CommandPlatform {
    private CommandPlatform() {}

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
