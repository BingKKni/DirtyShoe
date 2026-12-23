package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.EquipmentTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 在发出脱换护甲的原版容器或右键使用包前提前上传旧护甲脏污，防止服务端先解绑护甲 ID
@Mixin(MultiPlayerGameMode.class)
public abstract class EquipmentFlushMixin {
    // 容器操作或创造模式物品修改前先触发状态上报（26.x 中方法名为 handleContainerInput）
    @Inject(method = {"handleContainerInput", "handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$inventory(CallbackInfo ci) {
        flush();
    }

    // 主手或副手持靴子/护腿右键一键换装前先触发状态上报
    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$equip(CallbackInfoReturnable<InteractionResult> cir) {
        var player = Minecraft.getInstance().player;

        if (player != null && (EquipmentTracker.eligible(player.getMainHandItem()) || EquipmentTracker.eligible(player.getOffhandItem()))) {
            flush();
        }
    }

    // 触发会话层非强制增量同步
    private static void flush() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine != null) engine.session.flush(false);
    }
}
