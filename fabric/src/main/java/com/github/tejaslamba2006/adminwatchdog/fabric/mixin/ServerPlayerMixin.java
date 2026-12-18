package com.github.tejaslamba2006.adminwatchdog.fabric.mixin;

import com.github.tejaslamba2006.adminwatchdog.fabric.CommandMonitor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Prediction;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ServerPlayer.class)
public abstract class ServerPlayerMixin {
    @Inject(method = "setGameMode", at = @At("HEAD"))
    private void adminwatchdog$onSetGameMode(GameType mode, CallbackInfoReturnable<Boolean> cir) {
        CommandMonitor.onGameModeChange((ServerPlayer) (Object) this, mode);
    }

    @Inject(method = "drop(Lnet/minecraft/world/item/ItemStack;ZLnet/minecraft/util/Prediction;)Lnet/minecraft/world/entity/item/ItemEntity;",
            at = @At("RETURN"))
    private void adminwatchdog$onDrop(ItemStack itemStack, boolean thrownFromHand, Prediction prediction,
            CallbackInfoReturnable<ItemEntity> cir) {
        ItemEntity entity = cir.getReturnValue();
        if (thrownFromHand && entity != null) {
            CommandMonitor.onItemDropped((ServerPlayer) (Object) this, entity);
        }
    }
}
