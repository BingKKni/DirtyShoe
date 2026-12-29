package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.server.DirtyShoeServerCommands;
import com.mojang.brigadier.StringReader;
import net.minecraft.commands.arguments.EntityArgument;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// 仅本模组目标节点交由独立权限授权原版选择器
@Mixin(EntityArgument.class)
public abstract class TargetsArgumentMixin {
    // 兼顾服务端原始参数与客户端解码参数，其他指令继续使用原版权限
    @ModifyVariable(method = "parse(Lcom/mojang/brigadier/StringReader;Z)Lnet/minecraft/commands/arguments/selector/EntitySelector;",
        at = @At("HEAD"), argsOnly = true, index = 2, require = 1)
    private boolean dirtyshoe$parse(boolean allowed, StringReader reader, boolean originalAllowed) {
        return allowed || DirtyShoeServerCommands.allowsTargetSelectors(this, reader);
    }

    // 补全独立匹配构造参数，避免解析方法漏注入
    @ModifyArg(method = "listSuggestions", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/commands/arguments/selector/EntitySelectorParser;<init>(Lcom/mojang/brigadier/StringReader;Z)V"),
        index = 1, require = 1)
    private boolean dirtyshoe$suggestions(StringReader reader, boolean allowed) {
        return allowed || DirtyShoeServerCommands.allowsTargetSelectors(this, reader);
    }
}
