package com.jsse.autoedit;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.BlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.living.player.LocalClientPlayerEntity;
import net.minecraft.client.network.handler.ClientPlayNetworkHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.living.LivingEntity;
import net.minecraft.entity.living.player.PlayerEntity;
import net.minecraft.entity.living.player.PlayerInventory;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.ShearsItem;
import net.minecraft.item.SwordItem;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.c2s.play.PlayerMoveC2SPacket;
import net.minecraft.network.packet.c2s.play.SelectedSlotC2SPacket;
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

public final class AutoEditHandler {

    private static final double ATTACK_REACH = 3.0;
    private static final int HOTBAR_SIZE = 9;

    private static final float MIN_FLICK_SPEED = 1.0f;
    private static final float MAX_FLICK_SPEED = 28.0f;

    private static final double[] AIM_HEIGHTS = {0.5, 0.8, 0.2};
    private static final double[] AIM_OFFSETS = {0.0, 0.8, -0.8};

    private enum State { IDLE, BREAKING, AIMING, RETURNING }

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

    /** Server-visible rotation. The camera (player.yaw / player.pitch) is never written. */
    private static float cmdYaw, cmdPitch;
    private static float aimYaw, aimPitch;

    private static boolean spoofing = false;
    private static boolean allowSpoofPacket = false;

    private AutoEditHandler() {}

    // ---- Public entry points -------------------------------------------------

    public static void toggle(Minecraft mc) {
        toggled = !toggled;
        if (!toggled) abort(mc);
        Chat.print(mc, toggled ? "AutoEdit activated!" : "AutoEdit deactivated!");
    }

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

        setSlot(mc, shearsSlot);
        state = State.BREAKING;
    }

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
            Chat.print(mc, "Flick speed must be between " + (int) MIN_FLICK_SPEED
                    + " and " + (int) MAX_FLICK_SPEED + " degrees per tick, or 'max'.");
            return;
        }
        flickSpeed = value;
        Chat.print(mc, "AutoEdit flick speed: " + describeFlickSpeed());
    }

    private static String describeFlickSpeed() {
        return flickSpeed >= MAX_FLICK_SPEED
                ? "max (" + (int) MAX_FLICK_SPEED + " degrees/tick)"
                : String.format(Locale.ROOT, "%.1f degrees/tick", flickSpeed);
    }

    private static String describeTargets() {
        List<String> names = new ArrayList<>();
        for (TargetType type : TargetType.values()) {
            if (targets.contains(type)) names.add(type.key.toLowerCase(Locale.ROOT));
        }
        return String.join(", ", names);
    }

    public static void onAttackReleased(Minecraft mc) {
        if (state != State.IDLE) abort(mc);
    }

    // ---- Packet spoof hooks --------------------------------------------------

    public static boolean shouldSuppressPacket(Packet packet) {
        return spoofing && !allowSpoofPacket && packet instanceof PlayerMoveC2SPacket;
    }

    private static void sendSpoof(Minecraft mc) {
        if (!spoofing || mc.player == null) return;
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        if (handler == null) return;
        allowSpoofPacket = true;
        try {
            handler.sendPacket(new PlayerMoveC2SPacket.Angles(cmdYaw, cmdPitch, mc.player.onGround));
        } finally {
            allowSpoofPacket = false;
        }
    }

    // ---- Tick ----------------------------------------------------------------

    public static void tick(Minecraft mc) {
        if (mc.player == null || mc.world == null || mc.interactionManager == null) {
            reset();
            return;
        }

        updateHeadVisual(mc);

        if (state == State.IDLE) return;

        if (state == State.RETURNING) {
            if (!toggled || !isRunnable(mc)) {
                spoofing = false;
                reset();
                return;
            }
            onReturning(mc);
            return;
        }

        if (!toggled || !isRunnable(mc) || !isHolding(mc)) {
            abort(mc);
            return;
        }

        sendSpoof(mc);

        switch (state) {
            case BREAKING -> onBreaking(mc);
            case AIMING -> onAiming(mc);
            default -> {}
        }
    }

    // ---- State handlers ------------------------------------------------------

    private static void onBreaking(Minecraft mc) {
        PlayerInventory inv = mc.player.inventory;
        if (inv.selectedSlot != shearsSlot) {
            reset();
            return;
        }
        if (mc.world.isAir(targetPos)) {
            onBlockBroken(mc);
            return;
        }

        HitResult ray = mc.player.rayTrace(mc.interactionManager.getReach(), 1.0f);
        boolean onTarget = ray != null
                && ray.type == HitResult.Type.BLOCK
                && targetPos.equals(ray.getPos());
        if (!onTarget) abort(mc);
    }

    private static void onBlockBroken(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        List<LivingEntity> candidates = findTargets(mc);

        LivingEntity target = null;
        float wantedYaw = player.yaw;
        float wantedPitch = player.pitch;
        boolean needRotation = false;

        // 1) Real camera already hits someone — no flick needed.
        for (LivingEntity t : candidates) {
            if (canHit(mc, t, player.yaw, player.pitch)) {
                target = t;
                break;
            }
        }

        // 2) Otherwise find an aim point.
        if (target == null) {
            for (LivingEntity t : candidates) {
                float[] aim = findAim(mc, t);
                if (aim != null) {
                    target = t;
                    wantedYaw = aim[0];
                    wantedPitch = aim[1];
                    needRotation = true;
                    break;
                }
            }
        }

        if (target == null) {
            // Nobody hittable. Just replace the block and go back to sword.
            setSlot(mc, blockSlot);
            placeBlock(mc);
            setSlot(mc, swordSlot);
            targetPos = null;
            reset();
            return;
        }

        pendingTarget = target;

        if (!needRotation) {
            // Camera already on target — attack this tick, no flick.
            performAttackSequence(mc, target);
            return;
        }

        // Begin silent rotation. cmdYaw/Pitch starts at the real camera.
        aimYaw = player.yaw + AimMath.wrapDegrees(wantedYaw - player.yaw);
        aimPitch = AimMath.clampPitch(wantedPitch);
        cmdYaw = player.yaw;
        cmdPitch = player.pitch;
        spoofing = true;
        state = State.AIMING;
        sendSpoof(mc);
    }

    private static void onAiming(Minecraft mc) {
        if (pendingTarget == null || !pendingTarget.isAlive() || pendingTarget.removed) {
            abort(mc);
            return;
        }

        // Keep aim locked to the moving target.
        float[] aim = findAim(mc, pendingTarget);
        if (aim != null) {
            aimYaw = cmdYaw + AimMath.wrapDegrees(aim[0] - cmdYaw);
            aimPitch = AimMath.clampPitch(aim[1]);
        }

        if (advanceRotation(mc, mc.player, false)) {
            performAttackSequence(mc, pendingTarget);
        }
    }

    private static void performAttackSequence(Minecraft mc, LivingEntity target) {
        // Fast firing: all slot changes carry their own packet, sent in the right order.
        // Packet stream: C09(sword) -> C02(attack) -> C09(block) -> useBlock -> C09(sword)
        setSlot(mc, swordSlot);
        if (canHit(mc, target, cmdYaw, cmdPitch)) {
            attack(mc, target);
        }
        pendingTarget = null;

        if (blockSlot >= 0 && targetPos != null && mc.world.isAir(targetPos)) {
            setSlot(mc, blockSlot);
            placeBlock(mc);
        }

        setSlot(mc, swordSlot);
        targetPos = null;
        state = State.RETURNING;
    }

    private static void onReturning(Minecraft mc) {
        if (advanceRotation(mc, mc.player, true)) {
            spoofing = false;
            reset();
            return;
        }
        sendSpoof(mc);
    }

    // ---- Head visual (F5) ----------------------------------------------------

    /**
     * Makes the character's head visibly turn toward the aim in F5, while the
     * camera (player.yaw / player.pitch) stays where the player is actually looking.
     * The body stays oriented to the camera; only the head follows the aim.
     */
    private static void updateHeadVisual(Minecraft mc) {
        if (!spoofing || mc.player == null) return;
        mc.player.headYaw = cmdYaw;
    }

    // ---- Actions -------------------------------------------------------------

    private static void attack(Minecraft mc, Entity target) {
        mc.player.swingArm();
        mc.interactionManager.attackEntity(mc.player, target);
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

            Direction face = toward.getOpposite();
            Vec3d hit = new Vec3d(
                    targetPos.getX() + 0.5 + toward.getOffsetX() * 0.5,
                    targetPos.getY() + 0.5 + toward.getOffsetY() * 0.5,
                    targetPos.getZ() + 0.5 + toward.getOffsetZ() * 0.5);

            double outside = (eye.x - hit.x) * face.getOffsetX()
                    + (eye.y - hit.y) * face.getOffsetY()
                    + (eye.z - hit.z) * face.getOffsetZ();
            if (outside <= 0.0) continue;

            double distance = eye.distanceTo(hit);
            if (distance > reach) continue;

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

        boolean used = mc.interactionManager.useBlock(mc.player, mc.world, stack, bestNeighbor, bestFace, bestHit);
        if (used) mc.player.swingArm();
    }

    private static boolean isPlaceableAgainst(Minecraft mc, BlockPos pos) {
        Material material = mc.world.getBlockState(pos).getBlock().getMaterial();
        return material != Material.AIR && material.isSolid() && !material.isReplaceable();
    }

    // ---- Hit and aim tests ---------------------------------------------------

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

        HitResult block = mc.world.rayTrace(eye, end, false, false, true);
        if (block != null && block.type == HitResult.Type.BLOCK && block.facePos != null) {
            return entityDistance < eye.distanceTo(block.facePos);
        }
        return true;
    }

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

    private static List<LivingEntity> findTargets(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        Vec3d eye = player.getEyePosition(1.0f);
        List<Candidate> candidates = new ArrayList<>();

        for (Entity entity : mc.world.entities) {
            if (!(entity instanceof LivingEntity other) || other == player) continue;
            TargetType type = TargetType.classify(other);
            if (type == null || !targets.contains(type)) continue;
            if (other.removed || !other.isAlive()) continue;
            if (other instanceof PlayerEntity otherPlayer && otherPlayer.isSpectator()) continue;

            Box box = other.getShape();
            double distance = AimMath.distanceToBox(
                    eye.x, eye.y, eye.z,
                    box.minX, box.minY, box.minZ,
                    box.maxX, box.maxY, box.maxZ);
            if (distance > ATTACK_REACH + other.getPickRadius()) continue;

            candidates.add(new Candidate(other, distance));
        }

        candidates.sort(Comparator.comparingDouble(Candidate::distance));
        List<LivingEntity> result = new ArrayList<>(candidates.size());
        for (Candidate candidate : candidates) result.add(candidate.entity());
        return result;
    }

    // ---- Inventory -----------------------------------------------------------

    private static int findShearsSlot(PlayerInventory inv) {
        for (int i = 0; i < HOTBAR_SIZE; i++) {
            ItemStack stack = inv.getItem(i);
            if (stack != null && stack.getItem() instanceof ShearsItem) return i;
        }
        return -1;
    }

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

    /**
     * Changes the selected slot and immediately sends the C09 slot-change packet,
     * so the server sees the new slot before any subsequent attack/use packet in
     * the same tick. This is what makes fast firing pass Vulcan's Held Item Slot
     * badpackets check.
     */
    private static void setSlot(Minecraft mc, int slot) {
        if (slot < 0 || slot >= HOTBAR_SIZE) return;
        if (mc.player.inventory.selectedSlot == slot) return;
        mc.player.inventory.selectedSlot = slot;
        ClientPlayNetworkHandler handler = mc.getNetworkHandler();
        if (handler != null) {
            handler.sendPacket(new SelectedSlotC2SPacket(slot));
        }
    }

    // ---- Helpers -------------------------------------------------------------

    private static boolean isRunnable(Minecraft mc) {
        return mc.player != null && mc.world != null && mc.interactionManager != null
                && mc.screen == null && mc.player.isAlive();
    }

    private static boolean isHolding(Minecraft mc) {
        return mc.focused && mc.options.attackKey.isPressed();
    }

    private static boolean advanceRotation(Minecraft mc, LocalClientPlayerEntity player, boolean returning) {
        float targetYaw = returning ? player.yaw : aimYaw;
        float targetPitch = returning ? AimMath.clampPitch(player.pitch) : aimPitch;
        float grid = AimMath.sensitivityGrid(mc.options.mouseSensitivity);

        float[] next = AimMath.stepTowardGridded(
                cmdYaw, cmdPitch, targetYaw, targetPitch, flickSpeed, grid);
        cmdYaw = next[0];
        cmdPitch = AimMath.clampPitch(next[1]);

        return AimMath.angularDistance(cmdYaw, cmdPitch, targetYaw, targetPitch) < 1.0e-3f;
    }

    private static void abort(Minecraft mc) {
        LocalClientPlayerEntity player = mc.player;
        if (player != null && state != State.IDLE) {
            PlayerInventory inv = player.inventory;
            if (swordSlot >= 0
                    && (inv.selectedSlot == shearsSlot || inv.selectedSlot == blockSlot)) {
                setSlot(mc, swordSlot);
            }
        }

        targetPos = null;
        pendingTarget = null;

        if (spoofing) {
            state = State.RETURNING;
        } else {
            reset();
        }
    }

    private static void reset() {
        state = State.IDLE;
        spoofing = false;
        targetPos = null;
        pendingTarget = null;
        swordSlot = -1;
        shearsSlot = -1;
        blockSlot = -1;
    }
}
