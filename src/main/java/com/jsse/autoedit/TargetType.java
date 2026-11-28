package com.jsse.autoedit;

import net.minecraft.entity.Entity;
import net.minecraft.entity.living.mob.GolemEntity;
import net.minecraft.entity.living.mob.ambient.AmbientMobEntity;
import net.minecraft.entity.living.mob.monster.Monster;
import net.minecraft.entity.living.mob.passive.PassiveEntity;
import net.minecraft.entity.living.mob.water.WaterMobEntity;
import net.minecraft.entity.living.player.PlayerEntity;

import java.util.Locale;

/** Target categories selectable with {@code /autoedit targets ...}. Armor stands are never targets. */
enum TargetType {
    PLAYERS("players"),
    PASSIVE("passive"),
    MOBS("mobs");

    final String key;

    TargetType(String key) {
        this.key = key;
    }

    /** Category of an entity, or null if it is not a valid target at all. */
    static TargetType classify(Entity entity) {
        if (entity instanceof PlayerEntity) return PLAYERS;
        if (entity instanceof Monster) return MOBS;
        if (entity instanceof PassiveEntity
                || entity instanceof AmbientMobEntity
                || entity instanceof WaterMobEntity
                || entity instanceof GolemEntity) {
            return PASSIVE;
        }
        return null;
    }

    static TargetType parse(String word) {
        String w = word.toLowerCase(Locale.ROOT);
        for (TargetType type : values()) {
            if (type.key.equals(w)) return type;
        }
        return null;
    }
}
