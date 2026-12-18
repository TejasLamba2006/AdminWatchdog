package com.github.tejaslamba2006.adminwatchdog.fabric.mixin;

import com.github.tejaslamba2006.adminwatchdog.fabric.CommandMonitor;
import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Commands.class)
public abstract class CommandsMixin {
    // Every player, console and RCON command passes through here.
    @Inject(method = "performCommand", at = @At("HEAD"))
    private void adminwatchdog$onPerformCommand(ParseResults<CommandSourceStack> command, String commandString,
            CallbackInfo ci) {
        CommandMonitor.onPerformCommand(command.getContext().getSource(), commandString);
    }
}
