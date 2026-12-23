package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 在客户端发出脱换护甲的原版背包或右键使用包之前先同步旧护甲脏污，防止服务端先解绑 ID 后拒绝接收
@Mixin(MultiPlayerGameMode.class)
public abstract class EquipmentFlushMixin {
    // 点击背包或创造模式修改物品前先触发状态上报
    @Inject(method = {"handleInventoryMouseClick", "handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$inventory(CallbackInfo ci) {
        flush();
    }

    // 手持靴子或护腿右键一键换装前先触发状态上报
    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$equip(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (player != null && EquipmentTracker.eligible(player.getItemInHand(hand))) flush();
    }

    // 触发会话层非强制增量同步
    private static void flush() {
        DirtyShoeEngine engine = ClientRuntime.engine();

        if (engine != null) engine.session.flush(false);
    }
}
