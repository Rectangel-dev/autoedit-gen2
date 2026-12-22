package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void autoedit$rewriteMovement(Packet packet, CallbackInfo ci) {
        if (!AutoEditHandler.isSpoofing() || AutoEditHandler.isAllowSpoofPacket()) return;
        if (!(packet instanceof PlayerMoveC2SPacket move)) return;
        if (!move.hasAngles()) return;

        Packet rewritten = AutoEditHandler.rewriteMovePacket(move);
        if (rewritten != null) {
            ci.cancel();
            AutoEditHandler.sendRewritten(rewritten);
        }
    }
}
