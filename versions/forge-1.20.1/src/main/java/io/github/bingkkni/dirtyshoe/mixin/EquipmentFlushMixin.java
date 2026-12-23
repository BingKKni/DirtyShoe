package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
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

// 注入客户端多人交互发包入口，在换装或移动装备前先刷盘污渍状态避免竞态丢数据
@Mixin(MultiPlayerGameMode.class)
public abstract class EquipmentFlushMixin {
    // 背包点击与创造模式增删物品前主动同步一次，确保旧装备槽位数据先于换装包到达服务端
    @Inject(method = {"handleInventoryMouseClick", "handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$inventory(CallbackInfo ci) {
        flush();
    }

    // 右键使用手持靴子或护腿快捷穿戴前主动刷盘，防止原穿戴护甲污渍未及时上传
    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$equip(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (player != null && hand != null && EquipmentTracker.eligible(player.getItemInHand(hand))) flush();
    }

    // 触发当前会话的非强制增量同步
    private static void flush() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine != null) engine.session.flush(false);
    }
}
