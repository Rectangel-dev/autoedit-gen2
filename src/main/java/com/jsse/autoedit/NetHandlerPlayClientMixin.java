package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.network.NetHandlerPlayClient;
import net.minecraft.network.packet.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * In 1.8.9 the client sends packets through NetHandlerPlayClient.addToSendQueue.
 * While AutoEdit is spoofing a rotation, cancel every real C03PacketPlayer
 * movement packet; the spoofed Look-only packet is sent directly from
 * AutoEditHandler.sendSpoof and is not cancelled.
 */
@Mixin(NetHandlerPlayClient.class)
public class NetHandlerPlayClientMixin {

    @Inject(method = "addToSendQueue", at = @At("HEAD"), cancellable = true)
    private void autoedit$suppressRealRotation(Packet packetIn, CallbackInfo ci) {
        if (AutoEditHandler.shouldSuppressPacket(packetIn)) {
            ci.cancel();
        }
    }
}
