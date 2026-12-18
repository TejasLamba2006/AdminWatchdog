package com.github.tejaslamba2006.adminwatchdog.fabric.mixin;

import com.github.tejaslamba2006.adminwatchdog.fabric.CommandMonitor;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.ParseBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 26.4+: performCommand became static and takes the source directly.
@Mixin(Commands.class)
public abstract class CommandsMixin {
    // Every player, console and RCON command passes through here.
    @Inject(method = "performCommand", at = @At("HEAD"))
    private static void adminwatchdog$onPerformCommand(CommandSourceStack source, ParseBox.Result command,
            String commandString, CallbackInfo ci) {
        CommandMonitor.onPerformCommand(source, commandString);
    }
}
