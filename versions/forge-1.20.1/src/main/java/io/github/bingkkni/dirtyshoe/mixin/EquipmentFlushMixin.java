package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.EquipmentTracker;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Upload the old equipped piece BEFORE the vanilla inventory/use packet unbinds its ID. */
@Mixin(MultiPlayerGameMode.class)
public abstract class EquipmentFlushMixin {
    @Inject(method = {"handleInventoryMouseClick", "handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$inventory(CallbackInfo ci) {
        flush();
    }

    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$equip(Player player, InteractionHand hand, CallbackInfoReturnable<InteractionResult> cir) {
        if (player != null && hand != null && EquipmentTracker.eligible(player.getItemInHand(hand))) {
            flush();
        }
    }

    private static void flush() {
        var engine = DirtyShoeClient.engine();
        if (engine != null) engine.session.flush(false);
    }
}
