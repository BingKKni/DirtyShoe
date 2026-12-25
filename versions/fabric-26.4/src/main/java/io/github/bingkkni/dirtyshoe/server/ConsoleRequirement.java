package io.github.bingkkni.dirtyshoe.server;

import java.util.function.Predicate;
import net.fabricmc.fabric.api.permission.v1.PermissionContext;
import net.fabricmc.fabric.api.permission.v1.PermissionPredicates;
import net.minecraft.commands.CommandSourceStack;

// 26.4 拆分解析与补全指令树时只支持可转换的权限检查
final class ConsoleRequirement {
    private ConsoleRequirement() {}

    // 从权限上下文取回原始指令栈，缺失上下文时拒绝访问
    static Predicate<CommandSourceStack> consoleOnly() {
        return PermissionPredicates.custom(context ->
            DirtyShoeServerCommands.isConsole(context.get(PermissionContext.COMMAND_SOURCE_STACK)), false);
    }
}
