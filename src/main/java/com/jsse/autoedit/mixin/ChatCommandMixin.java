package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Locale;

@Mixin(LocalClientPlayerEntity.class)
public class ChatCommandMixin {

    @Inject(method = "sendChat", at = @At("HEAD"), cancellable = true)
    private void autoedit$chatCommand(String message, CallbackInfo ci) {
        String trimmed = message.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("/autoedit")) {
            AutoEditHandler.toggle(Minecraft.getInstance());
            ci.cancel();
        } else if (lower.startsWith("/autoedit ")) {
            AutoEditHandler.command(Minecraft.getInstance(), trimmed.substring("/autoedit ".length()));
            ci.cancel();
        }
    }
}
