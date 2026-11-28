package com.jsse.autoedit.mixin;

import com.jsse.autoedit.AutoEditHandler;
import net.minecraft.client.ClientPlayerInteractionManager;
import net.minecraft.client.Minecraft;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Both entry points run before vanilla syncs the held slot and sends the dig packet, so the swap to
 * shears lands before the first dig of the block and the dig is never restarted by a tool change.
 */
@Mixin(ClientPlayerInteractionManager.class)
public abstract class ClientPlayerInteractionManagerMixin {

    // Vanilla's delay between two blocks; while it runs, no dig starts, so we keep the sword.
    @Shadow
    private int miningCooldown;

    // Held attack key: called every tick with the block under the crosshair.
    @Inject(method = "tickBlockMining", at = @At("HEAD"))
    private void autoedit$beforeTickMining(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
        if (this.miningCooldown > 0) return;
        AutoEditHandler.beforeMining(Minecraft.getInstance(), pos);
    }

    // Fresh click on a block.
    @Inject(method = "startMiningBlock", at = @At("HEAD"))
    private void autoedit$beforeStartMining(BlockPos pos, Direction face, CallbackInfoReturnable<Boolean> cir) {
        AutoEditHandler.beforeMining(Minecraft.getInstance(), pos);
    }
}
