package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.brigadier.tree.RootCommandNode;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServerCommands;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 客户端解码完成后按完整节点路径登记本模组目标参数
@Mixin(ClientboundCommandsPacket.class)
public abstract class TargetsCommandTreeMixin {
    // 只登记目标参数实例，选择器解析仍要求完整命令前缀匹配
    @Inject(method = "getRoot", at = @At("RETURN"), require = 1)
    private void dirtyshoe$targets(CallbackInfoReturnable<RootCommandNode<?>> result) {
        DirtyShoeServerCommands.registerDecodedTargets(result.getReturnValue());
    }
}
