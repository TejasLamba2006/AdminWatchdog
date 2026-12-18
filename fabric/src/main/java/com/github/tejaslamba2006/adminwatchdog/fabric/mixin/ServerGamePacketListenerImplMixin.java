package com.github.tejaslamba2006.adminwatchdog.fabric.mixin;

import com.github.tejaslamba2006.adminwatchdog.fabric.CommandMonitor;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerGamePacketListenerImplMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "handleSetCreativeModeSlot", at = @At("HEAD"))
    private void adminwatchdog$onCreativeSlot(ServerboundSetCreativeModeSlotPacket packet, CallbackInfo ci) {
        // The handler first runs on the network thread, re-queues itself and throws; only the server-thread run counts.
        if (!this.player.level().getServer().isSameThread()) {
            return;
        }
        CommandMonitor.onCreativeSlot(this.player, packet.slotNum(), packet.itemStack());
    }
}
