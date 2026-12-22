package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.network.packet.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void autoedit$suppressRealRotation(Packet packetIn, CallbackInfo ci) {
        if (AutoEditHandler.shouldSuppressPacket(packetIn)) {
            ci.cancel();
        }
    }
}
