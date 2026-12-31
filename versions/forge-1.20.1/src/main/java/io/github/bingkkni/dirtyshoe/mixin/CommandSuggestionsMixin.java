package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.suggestion.Suggestions;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodCommands;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.CommandSuggestions;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 动态向聊天框指令补全注入已授权的血渍子命令与百分比参数提示，并在撤权时立即清理已打开候选
@Mixin(CommandSuggestions.class)
public abstract class CommandSuggestionsMixin {
    @Unique private int dirtyshoe$bloodParseGen;
    @Shadow private boolean allowSuggestions;
    @Shadow @Final private boolean commandsOnly;
    @Shadow private boolean keepSuggestions;
    @Shadow @Final Minecraft minecraft;
    @Shadow @Final EditBox input;
    @Shadow @Final private List<FormattedCharSequence> commandUsage;
    @Shadow private ParseResults<SharedSuggestionProvider> currentParse;
    @Shadow private CompletableFuture<Suggestions> pendingSuggestions;
    @Unique private CompletableFuture<Suggestions> dirtyshoe$bloodFuture;

    // 刷新指令解析与使用提示
    @Shadow
    private void updateUsageInfo() {}

    // 隐藏当前补全列表
    @Shadow
    public abstract void hide();

    // 撤权或策略换代后立即清除血渍专用解析、候选列表、行内补全与残留提示
    @Unique
    private void dirtyshoe$discardExpiredBloodSuggestions() {
        if (dirtyshoe$bloodFuture == null || pendingSuggestions != dirtyshoe$bloodFuture) return;
        if (dirtyshoe$bloodParseGen == BloodCommands.policyGeneration()
                && BloodCommands.isAuthorized(minecraft)) return;
        currentParse = null;
        dirtyshoe$bloodFuture = null;
        hide();
        input.setSuggestion(null);
        commandUsage.clear();
        // 阻止旧异步回调继续使用已经失效的解析结果
        pendingSuggestions = new CompletableFuture<>();
    }

    // 在刷新、渲染与展示候选前复核授权，避免撤权后已打开的补全框滞留
    @Inject(method = {"updateCommandInfo", "render", "showSuggestions", "renderUsage"}, at = @At("HEAD"))
    private void dirtyshoe$clearStaleBloodParse(CallbackInfo ci) {
        dirtyshoe$discardExpiredBloodSuggestions();
    }

    // 在键鼠交互、候选渲染及辅助朗读前复核授权
    @Inject(method = {"keyPressed", "mouseClicked", "mouseScrolled", "renderSuggestions", "getNarrationMessage"}, at = @At("HEAD"))
    private void dirtyshoe$guardBloodInput(CallbackInfoReturnable<?> ci) {
        dirtyshoe$discardExpiredBloodSuggestions();
    }

    // 在原版补全计算完成后按当前动态权限合并血渍子命令建议
    @Inject(method = "updateCommandInfo", at = @At("TAIL"))
    private void dirtyshoe$augmentBloodSuggestions(CallbackInfo ci) {
        BloodCommands.augmentSuggestions(
            minecraft,
            input.getValue(),
            input.getCursorPosition(),
            commandsOnly,
            allowSuggestions,
            keepSuggestions,
            pendingSuggestions,
            parsed -> currentParse = parsed,
            future -> {
                dirtyshoe$bloodFuture = future;
                dirtyshoe$bloodParseGen = BloodCommands.policyGeneration();
                pendingSuggestions = future;
                future.thenRun(() -> minecraft.execute(() -> {
                    if (pendingSuggestions != future || !future.isDone()
                            || dirtyshoe$bloodParseGen != BloodCommands.policyGeneration()
                            || !BloodCommands.isAuthorized(minecraft)) return;
                    // 清空原版同步回调遗留的报错行后再基于合并补全重建用法提示
                    commandUsage.clear();
                    updateUsageInfo();
                }));
            }
        );
    }
}
