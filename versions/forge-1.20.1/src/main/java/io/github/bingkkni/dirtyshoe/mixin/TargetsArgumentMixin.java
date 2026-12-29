package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.server.DirtyShoeServerCommands;
import com.mojang.brigadier.StringReader;
import net.minecraft.commands.arguments.EntityArgument;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// 旧版解析天然接受选择器，仅修正本模组补全入口
@Mixin(EntityArgument.class)
public abstract class TargetsArgumentMixin {
    // 独立匹配补全构造参数，求值权限仍由目标执行上下文限定
    @ModifyArg(method = "listSuggestions", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/commands/arguments/selector/EntitySelectorParser;<init>(Lcom/mojang/brigadier/StringReader;Z)V"),
        index = 1, require = 1)
    private boolean dirtyshoe$suggestions(StringReader reader, boolean allowed) {
        return allowed || DirtyShoeServerCommands.allowsTargetSelectors(this, reader);
    }
}
