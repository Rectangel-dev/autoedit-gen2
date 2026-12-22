package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Cancels the vanilla movement packet while AutoEdit is spoofing a rotation.
 * The only PlayerMoveC2SPacket that survives is the LookOnly sent by
 * AutoEditHandler.sendSpoof, so the camera never leaves the player's real look.
 */
@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void autoedit$suppressRealRotation(Packet<?> packet, CallbackInfo ci) {
        if (AutoEditHandler.shouldSuppressPacket(packet)) {
            ci.cancel();
        }
    }
}
