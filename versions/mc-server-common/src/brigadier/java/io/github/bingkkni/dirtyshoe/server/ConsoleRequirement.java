package io.github.bingkkni.dirtyshoe.server;

import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;

// 直接在原始指令树上验证控制台来源
final class ConsoleRequirement {
    private ConsoleRequirement() {}

    // 提供原版指令栈的来源检查
    static Predicate<CommandSourceStack> consoleOnly() {
        return DirtyShoeServerCommands::isConsole;
    }
}
