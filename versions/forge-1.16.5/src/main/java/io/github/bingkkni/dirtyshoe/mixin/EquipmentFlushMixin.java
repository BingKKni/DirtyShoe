package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.ArmorIdentity;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.DirtyShoeEngine;
import net.minecraft.client.multiplayer.PlayerController;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.container.ClickType;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ActionResultType;
import net.minecraft.util.Hand;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Upload the old equipped piece BEFORE the vanilla inventory/use packet unbinds its ID. */
@Mixin(PlayerController.class)
public abstract class EquipmentFlushMixin {
    @Inject(method = "handleInventoryMouseClick", at = @At("HEAD"))
    private void dirtyshoe$inventoryClick(int containerId, int slotNum, int buttonNum, ClickType clickType,
                                          PlayerEntity player, CallbackInfoReturnable<ItemStack> cir) {
        flush();
    }

    @Inject(method = {"handleCreativeModeItemAdd", "handleCreativeModeItemDrop"}, at = @At("HEAD"))
    private void dirtyshoe$creativeInventory(CallbackInfo ci) {
        flush();
    }

    @Inject(method = "useItem", at = @At("HEAD"))
    private void dirtyshoe$useItem(PlayerEntity player, World level, Hand hand, CallbackInfoReturnable<ActionResultType> cir) {
        if (player != null && hand != null && ArmorIdentity.eligible(player.getItemInHand(hand))) {
            flush();
        }
    }

    private static void flush() {
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine != null) engine.session.flush();
    }
}
