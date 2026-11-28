package com.jsse.autoedit;

import net.minecraft.client.Minecraft;
import net.minecraft.text.LiteralText;

public final class Chat {
    private Chat() {}

    public static void print(Minecraft mc, String msg) {
        if (mc.player == null) return;
        mc.player.addMessage(new LiteralText(msg));
    }
}