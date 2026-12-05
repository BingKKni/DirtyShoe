package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.EquipmentTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.InteractionResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Upload the old equipped piece BEFORE the vanilla inventory/use packet unbinds its ID. */
@Mixin(MultiPlayerGameMode.class)
public abstract class EquipmentFlushMixin {
    @Inject(method = {"handleContainerInput", "handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$inventory(CallbackInfo ci) { flush(); }

    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$equip(CallbackInfoReturnable<InteractionResult> cir) {
        var player = Minecraft.getInstance().player;
        if (player != null && (EquipmentTracker.eligible(player.getMainHandItem()) || EquipmentTracker.eligible(player.getOffhandItem()))) {
            flush();
        }
    }

    private static void flush() {
        var engine = DirtyShoeClient.engine();
        if (engine != null) engine.session.flush(false);
    }
}
