package com.jsse.autoedit;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ShearsItem;
import net.minecraft.item.SwordItem;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.HitResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Auto-edit: while attack is held and a wool block is about to be mined with a sword, swap to
 * shears, let the block break, hit the opponent, put the block back and return to the sword.
 *
 * <p>Sequence per cycle (all on the client thread):
 * <ol>
 *   <li>{@link #beforeMining}: runs right before vanilla sends the first dig packet, so the very
 *       first dig already uses the shears.</li>
 *   <li>{@link #tick} (BREAKING): wait for the block to turn to air.</li>
 *   <li>Block gone: if the current crosshair can already hit an opponent, attack without touching
 *       the rotation. Otherwise flick to a point that is actually hittable (at the configured
 *       flick speed), attack one tick after arriving (so the server has the new rotation first),
 *       and flick back.</li>
 *   <li>Place the block back against a face that is visible and within reach.</li>
 * </ol>
 *
 * <p>Releasing attack at any point returns to the sword and restores the rotation.
 */
public final class AutoEditHandler {

    /** Vanilla survival entity reach, measured from the eye to the (expanded) hitbox. */
    private static final double ATTACK_REACH = 3.0;
    /** cos(60 degrees): the opponent must be roughly in front of the player. */
    private static final double MIN_LOOK_DOT = 0.5;
    private static final int HOTBAR_SIZE = 9;

    /** Flick speed limits in degrees per tick. The maximum is at least the longest possible turn, i.e. instant. */
    private static final float MIN_FLICK_SPEED = 1.0f;
    private static final float MAX_FLICK_SPEED = 360.0f;

    /** Fractions of the hitbox height to try when aiming: chest, head, legs. */
    private static final double[] AIM_HEIGHTS = {0.5, 0.8, 0.2};
    /** Horizontal offsets as a fraction of the hitbox half-width: centre first, then both edges. */
    private static final double[] AIM_OFFSETS = {0.0, 0.8, -0.8};

    private enum State { IDLE, BREAKING, AIMING, AIMED, RETURNING }

    private record Candidate(LivingEntity entity, double distance) {}

    private static State state = State.IDLE;
    private static boolean toggled = false;
    private static final Set<TargetType> targets = EnumSet.of(TargetType.PLAYERS);

    private static int swordSlot = -1;
    private static int shearsSlot = -1;
    private static int blockSlot = -1;
    private static BlockPos targetPos = null;

    private static LivingEntity pendingTarget = null;
    private static float flickSpeed = MAX_FLICK_SPEED;

    private static float savedYaw, savedPitch;   // rotation before the flick
    private static float aimYaw, aimPitch;       // rotation that hits the target
    private static float cmdYaw, cmdPitch;       // rotation we last wrote (what the server has seen)
    private static float mouseYaw, mousePitch;   // mouse movement accumulated during the flick

    private AutoEditHandler() {}

    // ---- Public entry points (called from mixins) ---------------------

    public static void toggle(Minecraft mc) {
        toggled = !toggled;
        if (!toggled) abort(mc);
        Chat.print(mc, toggled ? "AutoEdit activated!" : "AutoEdit deactivated!");
    }

    /**
     * Called at the head of the interaction manager's block-mining entry points, i.e. right before
     * vanilla would start or continue digging {@code pos}. Swapping here means the first dig packet
     * already carries the shears.
     */
    public static void beforeMining(Minecraft mc, BlockPos pos) {
        if (!toggled || state != State.IDLE || pos == null) return;
        if (!isRunnable(mc) || !isHolding(mc)) return;

        PlayerInventory inv = mc.player.inventory;
        ItemStack held = inv.getSelectedItem();
        if (held == null || !(held.getItem() instanceof SwordItem)) return;

        BlockState blockState = mc.world.getBlockState(pos);
        Block block = blockState.getBlock();
        if (block.getMaterial() != Material.WOOL) return;

        int shears = findShearsSlot(inv);
        if (shears < 0) return;

        swordSlot = inv.selectedSlot;
        shearsSlot = shears;
        blockSlot = findBlockSlot(inv, block, block.getMetadataFromState(blockState));
        targetPos = new BlockPos(pos.getX(), pos.getY(), pos.getZ());
        pendingTarget = null;

        inv.selectedSlot = shearsSlot;
        state = State.BREAKING;
    }

    /** Handles {@code /autoedit <args>}; prints feedback in chat. */
    public static void command(Minecraft mc, String args) {
        String[] words = args.trim().split("[\\s,]+");
        switch (words[0].toLowerCase(Locale.ROOT)) {
            case "targets" -> setTargets(mc, words);
            case "speed" -> setFlickSpeed(mc, words);
            default -> Chat.print(mc, "Usage: /autoedit | targets [players] [passive] [mobs] [all] | speed <deg/tick|max>");
        }
    }

    private static void setTargets(Minecraft mc, String[] words) {
        if (words.length == 1) {
            Chat.print(mc, "AutoEdit targets: " + describeTargets());
            return;
        }

        Set<TargetType> parsed = EnumSet.noneOf(TargetType.class);
        for (int i = 1; i < words.length; i++) {
            if ("all".equalsIgnoreCase(words[i])) {
                parsed.addAll(EnumSet.allOf(TargetType.class));
                continue;
            }
            TargetType type = TargetType.parse(words[i]);
            if (type == null) {
                Chat.print(mc, "Unknown target '" + words[i] + "'. Use: players, passive, mobs, all");
                return;
            }
            parsed.add(type);
        }

        targets.clear();
        targets.addAll(parsed);
        Chat.print(mc, "AutoEdit targets: " + describeTargets());
    }

    private static void setFlickSpeed(Minecraft mc, String[] words) {
        if (words.length == 1) {
            Chat.print(mc, "AutoEdit flick speed: " + describeFlickSpeed());
            return;
        }

        float value;
        if ("max".equalsIgnoreCase(words[1])) {
            value = MAX_FLICK_SPEED;
        } else {
            try {
                value = Float.parseFloat(words[1]);
            } catch (NumberFormatException e) {
                Chat.print(mc, "Flick speed must be a number or 'max'.");
                return;
            }
        }
        if (!(value >= MIN_FLICK_SPEED && value <= MAX_FLICK_SPEED)) {
            Chat.print(mc, "Flick speed must be between " + (int) MIN_FLICK_SPEED + " and "
                    + (int) MAX_FLICK_SPEED + " degrees per tick, or 'max'.");
            return;
        }

        flickSpeed = value;
        Chat.print(mc, "AutoEdit flick speed: " + describeFlickSpeed());
    }

    private static String describeFlickSpeed() {
        return flickSpeed >= MAX_FLICK_SPEED
                ? "max (instant)"
                : String.format(Locale.ROOT, "%.1f degrees/tick", flickSpeed);
    }

    private static String describeTargets() {
        List<String> names = new ArrayList<>();
        for (TargetType type : TargetType.values()) {
            if (targets.contains(type)) names.add(type.key.toLowerCase(Locale.ROOT));
        }
        return String.join(", ", names);
    }

    /** Called when vanilla processes the attack key as released (or unusable). */
    public static void onAttackReleased(Minecraft mc) {
        if (state != State.IDLE) abort(mc);
    }

    public static void tick(Minecraft mc) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            reset();
            return;
        }
        if (state == State.IDLE) return;
        if (!toggled || !isRunnable(mc) || !isHolding(mc)) {
            abort(mc);
            return;
        }

        switch (state) {
            case BREAKING -> onBreaking(mc);
            case AIMING -> onAiming(mc);
            case AIMED -> onAimed(mc);
            case RETURNING -> onReturning(mc);
            default -> { }
        }
    }

    // ---- State handlers -----------------------------------------------

    private static void onBreaking(Minecraft mc) {
        PlayerInventory inv = mc.player.inventory;
        if (inv.selectedSlot != shearsSlot) {
            // The player picked another slot themselves: stand down without fighting them.
            reset();
            return;
        }

        if (mc.world.isAir(targetPos)) {
            onBlockBroken(mc);
            return;
        }

        // Still mining: make sure the crosshair is still on the block, otherwise give the sword back.
        HitResult ray = mc.player.rayTrace(mc.interactionManager.getReach(), 1.0f);
        boolean onTarget = ray != null
                && ray.type == HitResult.Type.BLOCK
                && targetPos.equals(ray.getPos());
        if (!onTarget) abort(mc);
    }

    private static void onBlockBroken(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        List<LivingEntity> candidates = findTargets(mc);

        // 1) Already able to hit someone with the current rotation: do not aim at all.
        for (LivingEntity target : candidates) {
            if (canHit(mc, target, player.yaw, player.pitch)) {
                attack(mc, target);
                finish(mc);
                return;
            }
        }

        // 2) Not on target: aim at a point that is genuinely hittable (reach and line of sight).
        for (LivingEntity target : candidates) {
            float[] aim = findAim(mc, target);
            if (aim != null) {
                beginAim(mc, target, aim[0], aim[1]);
                return;
            }
        }

        // 3) Nobody hittable (out of reach or behind cover): no aiming, no hit, just replace.
        finish(mc);
    }

    private static void beginAim(Minecraft mc, LivingEntity target, float yaw, float pitch) {
        LocalClientPlayerEntity player = mc.player;
        savedYaw = player.yaw;
        savedPitch = player.pitch;
        aimYaw = savedYaw + AimMath.wrapDegrees(yaw - savedYaw);
        aimPitch = AimMath.clampPitch(pitch);
        cmdYaw = savedYaw;
        cmdPitch = savedPitch;
        mouseYaw = 0.0f;
        mousePitch = 0.0f;

        player.inventory.selectedSlot = swordSlot;
        pendingTarget = target;
        state = State.AIMING;

        // At max speed this already arrives in this tick, exactly like an instant flick.
        if (advanceRotation(player, false)) state = State.AIMED;
    }

    /** Flicking out toward the target at the configured speed. */
    private static void onAiming(Minecraft mc) {
        // A slow flick takes several ticks and the opponent keeps moving: refresh the aim point.
        // If no hittable point remains, keep the last one; the attack is re-validated anyway.
        if (pendingTarget != null && pendingTarget.isAlive() && !pendingTarget.removed) {
            float[] aim = findAim(mc, pendingTarget);
            if (aim != null) {
                aimYaw = cmdYaw + AimMath.wrapDegrees(aim[0] - cmdYaw);
                aimPitch = AimMath.clampPitch(aim[1]);
            }
        }
        if (advanceRotation(mc.player, false)) state = State.AIMED;
    }

    /**
     * Runs the tick after the aim arrived: the server has the aimed rotation by now, so the attack is
     * sent with the rotation it is supposed to have. Then the block goes back and the flick returns.
     */
    private static void onAimed(Minecraft mc) {
        LivingEntity target = pendingTarget;
        if (target != null && canHit(mc, target, cmdYaw, cmdPitch)) {
            attack(mc, target);
        }
        placeBlock(mc);
        mc.player.inventory.selectedSlot = swordSlot;

        state = State.RETURNING;
        if (advanceRotation(mc.player, true)) reset();
    }

    /** Flicking back to where the player was looking, keeping mouse movement made meanwhile. */
    private static void onReturning(Minecraft mc) {
        if (advanceRotation(mc.player, true)) reset();
    }

    // ---- Actions ------------------------------------------------------

    private static void attack(Minecraft mc, Entity target) {
        mc.player.inventory.selectedSlot = swordSlot;
        mc.player.swingArm();
        mc.interactionManager.attackEntity(mc.player, target);
    }

    /** Places the block back, returns to the sword and ends the cycle. */
    private static void finish(Minecraft mc) {
        placeBlock(mc);
        mc.player.inventory.selectedSlot = swordSlot;
        reset();
    }

    private static void placeBlock(Minecraft mc) {
        if (blockSlot < 0 || targetPos == null) return;
        if (!mc.world.isAir(targetPos)) return;

        PlayerInventory inv = mc.player.inventory;
        ItemStack stack = inv.getItem(blockSlot);
        if (stack == null || stack.size <= 0) return;

        Vec3d eye = mc.player.getEyePosition(1.0f);
        double reach = mc.interactionManager.getReach();

        BlockPos bestNeighbor = null;
        Direction bestFace = null;
        Vec3d bestHit = null;
        double bestDistance = Double.MAX_VALUE;

        for (Direction toward : Direction.values()) {
            BlockPos neighbor = targetPos.offset(toward);
            if (!isPlaceableAgainst(mc, neighbor)) continue;

            // Face of the neighbor that touches the target; its centre is the click point.
            Direction face = toward.getOpposite();
            Vec3d hit = new Vec3d(
                    targetPos.getX() + 0.5 + toward.getOffsetX() * 0.5,
                    targetPos.getY() + 0.5 + toward.getOffsetY() * 0.5,
                    targetPos.getZ() + 0.5 + toward.getOffsetZ() * 0.5);

            // The eye must be on the outer side of that face, otherwise it is a back face.
            double outside = (eye.x - hit.x) * face.getOffsetX()
                    + (eye.y - hit.y) * face.getOffsetY()
                    + (eye.z - hit.z) * face.getOffsetZ();
            if (outside <= 0.0) continue;

            double distance = eye.distanceTo(hit);
            if (distance > reach) continue;

            // Line of sight: nothing else may sit between the eye and the face.
            HitResult los = mc.world.rayTrace(eye, hit, false, false, true);
            if (los != null && los.type == HitResult.Type.BLOCK && !neighbor.equals(los.getPos())) continue;

            if (distance < bestDistance) {
                bestDistance = distance;
                bestNeighbor = neighbor;
                bestFace = face;
                bestHit = hit;
            }
        }

        if (bestNeighbor == null) return;

        inv.selectedSlot = blockSlot;
        boolean used = mc.interactionManager.useBlock(
                mc.player, mc.world, stack, bestNeighbor, bestFace, bestHit);
        if (used) mc.player.swingArm();
    }

    private static boolean isPlaceableAgainst(Minecraft mc, BlockPos pos) {
        Material material = mc.world.getBlockState(pos).getBlock().getMaterial();
        return material != Material.AIR && material.isSolid() && !material.isReplaceable();
    }

    // ---- Hit and aim tests --------------------------------------------

    /**
     * Mirrors what vanilla's crosshair would pick for an entity: ray from the eye along the given
     * rotation against the hitbox grown by the pick radius, within reach, and not behind a block.
     */
    private static boolean canHit(Minecraft mc, LivingEntity target, float yaw, float pitch) {
        if (!target.isAlive() || target.removed || !target.hasCollision()) return false;

        Vec3d eye = mc.player.getEyePosition(1.0f);
        double[] look = AimMath.lookVector(yaw, pitch);
        Vec3d end = eye.add(look[0] * ATTACK_REACH, look[1] * ATTACK_REACH, look[2] * ATTACK_REACH);

        float border = target.getPickRadius();
        Box box = target.getShape().grown(border, border, border);

        double entityDistance;
        if (box.contains(eye)) {
            entityDistance = 0.0;
        } else {
            HitResult hit = box.clip(eye, end);
            if (hit == null || hit.facePos == null) return false;
            entityDistance = eye.distanceTo(hit.facePos);
        }
        if (entityDistance > ATTACK_REACH) return false;

        // Walls: a block that is hit at or before the entity blocks the attack.
        HitResult block = mc.world.rayTrace(eye, end, false, false, true);
        if (block != null && block.type == HitResult.Type.BLOCK && block.facePos != null) {
            return entityDistance < eye.distanceTo(block.facePos);
        }
        return true;
    }

    /** Finds a rotation that satisfies {@link #canHit}, or null when none of the sample points do. */
    private static float[] findAim(Minecraft mc, LivingEntity target) {
        LocalClientPlayerEntity player = mc.player;
        Vec3d eye = player.getEyePosition(1.0f);
        Box box = target.getShape();

        double midX = (box.minX + box.maxX) * 0.5;
        double midZ = (box.minZ + box.maxZ) * 0.5;
        double halfX = (box.maxX - box.minX) * 0.5;
        double halfZ = (box.maxZ - box.minZ) * 0.5;
        double height = box.maxY - box.minY;

        for (double heightFraction : AIM_HEIGHTS) {
            for (double offsetX : AIM_OFFSETS) {
                for (double offsetZ : AIM_OFFSETS) {
                    double dx = midX + offsetX * halfX - eye.x;
                    double dy = box.minY + height * heightFraction - eye.y;
                    double dz = midZ + offsetZ * halfZ - eye.z;

                    float yaw = AimMath.yawTo(dx, dz, player.yaw);
                    float pitch = AimMath.pitchTo(dx, dy, dz);
                    if (canHit(mc, target, yaw, pitch)) return new float[] {yaw, pitch};
                }
            }
        }
        return null;
    }

    /** Enabled-category targets in reach and roughly in front of the player, nearest first. */
    private static List<LivingEntity> findTargets(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        Vec3d eye = player.getEyePosition(1.0f);
        double[] look = AimMath.lookVector(player.yaw, player.pitch);

        List<Candidate> candidates = new ArrayList<>();
        for (Entity entity : mc.world.entities) {
            if (!(entity instanceof LivingEntity other) || other == player) continue;
            TargetType type = TargetType.classify(other);
            if (type == null || !targets.contains(type)) continue;
            if (other.removed || !other.isAlive()) continue;
            if (other instanceof PlayerEntity otherPlayer && otherPlayer.isSpectator()) continue;

            Box box = other.getShape();
            double distance = AimMath.distanceToBox(eye.x, eye.y, eye.z,
                    box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
            if (distance > ATTACK_REACH + other.getPickRadius()) continue;

            double dx = (box.minX + box.maxX) * 0.5 - eye.x;
            double dy = (box.minY + box.maxY) * 0.5 - eye.y;
            double dz = (box.minZ + box.maxZ) * 0.5 - eye.z;
            double length = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (length > 1.0e-6) {
                double dot = (look[0] * dx + look[1] * dy + look[2] * dz) / length;
                if (dot < MIN_LOOK_DOT) continue;
            }
            candidates.add(new Candidate(other, distance));
        }

        candidates.sort(Comparator.comparingDouble(Candidate::distance));
        List<LivingEntity> result = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) result.add(candidate.entity());
        return result;
    }

    // ---- Inventory ----------------------------------------------------

    private static int findShearsSlot(PlayerInventory inv) {
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack != null && stack.getItem() instanceof ShearsItem) return i;
        }
        return -1;
    }

    /** Prefers the same block and colour as the one that was broken, then any wool, then any block. */
    private static int findBlockSlot(PlayerInventory inv, Block broken, int brokenMetadata) {
        int bestSlot = -1;
        int bestScore = 0;
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack == null || stack.size <= 0) continue;
            if (!(stack.getItem() instanceof BlockItem blockItem)) continue;

            Block block = blockItem.getBlock();
            int score = 1;
            if (block.getMaterial() == Material.WOOL) score = 2;
            if (block == broken && stack.getMetadata() == brokenMetadata) score = 3;
            if (score > bestScore) {
                bestScore = score;
                bestSlot = i;
            }
        }
        return bestSlot;
    }

    // ---- Helpers ------------------------------------------------------

    private static boolean isRunnable(Minecraft mc) {
        return mc.player != null
                && mc.world != null
                && mc.interactionManager != null
                && mc.screen == null
                && mc.player.isAlive();
    }

    private static boolean isHolding(Minecraft mc) {
        return mc.focused && mc.options.attackKey.isPressed();
    }

    private static void setRotation(LocalClientPlayerEntity player, float yaw, float pitch) {
        player.yaw = yaw;
        player.lastYaw = yaw;
        player.pitch = pitch;
        player.lastPitch = pitch;
    }

    private static void accumulateMouse(LocalClientPlayerEntity player) {
        mouseYaw += player.yaw - cmdYaw;
        mousePitch += player.pitch - cmdPitch;
    }

    /**
     * Moves the player's rotation one step (at flickSpeed) toward the aim, or back toward the saved
     * rotation plus accumulated mouse movement. Returns true once the destination is reached.
     */
    private static boolean advanceRotation(LocalClientPlayerEntity player, boolean returning) {
        accumulateMouse(player);

        float targetYaw = returning ? savedYaw + mouseYaw : aimYaw;
        float targetPitch = returning ? AimMath.clampPitch(savedPitch + mousePitch) : aimPitch;

        float[] next = AimMath.stepToward(cmdYaw, cmdPitch, targetYaw, targetPitch, flickSpeed);
        cmdYaw = next[0];
        cmdPitch = next[1];
        setRotation(player, cmdYaw, cmdPitch);
        return AimMath.angularDistance(cmdYaw, cmdPitch, targetYaw, targetPitch) < 1.0e-3f;
    }

    /** Snaps straight back to the saved rotation, keeping mouse movement made during the flick. */
    private static void restoreRotation(LocalClientPlayerEntity player) {
        accumulateMouse(player);
        setRotation(player, savedYaw + mouseYaw, AimMath.clampPitch(savedPitch + mousePitch));
    }

    /** Stops the cycle without hitting or placing: sword back in hand, rotation back if it was moved. */
    private static void abort(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        if (player != null && state != State.IDLE) {
            if (state == State.AIMING || state == State.AIMED || state == State.RETURNING) {
                restoreRotation(player);
            }

            // Only undo our own slot changes; never override a slot the player chose.
            PlayerInventory inv = player.inventory;
            if (swordSlot >= 0 && (inv.selectedSlot == shearsSlot || inv.selectedSlot == blockSlot)) {
                inv.selectedSlot = swordSlot;
            }
        }
        reset();
    }

    private static void reset() {
        state = State.IDLE;
        targetPos = null;
        pendingTarget = null;
        swordSlot = -1;
        shearsSlot = -1;
        blockSlot = -1;
    }
}
