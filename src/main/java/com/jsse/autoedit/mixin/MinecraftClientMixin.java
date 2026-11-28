package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftClientMixin {

    @Inject(method = "tick", at = @At("HEAD"))
    private void autoedit$tick(CallbackInfo ci) {
        AutoEditHandler.tick((Minecraft) (Object) this);
    }

    // Vanilla calls this once per tick with "attack key held (and focused, no screen)".
    // A release is handled here so the sword is back in the same tick the button comes up.
    @Inject(method = "handleMouseDown", at = @At("HEAD"))
    private void autoedit$mouseDown(boolean leftClick, CallbackInfo ci) {
        if (!leftClick) {
            AutoEditHandler.onAttackReleased((Minecraft) (Object) this);
        }
    }
}
