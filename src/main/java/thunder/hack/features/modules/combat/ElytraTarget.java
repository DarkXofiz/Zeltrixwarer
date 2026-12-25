package thunder.hack.features.modules.combat;

import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.entity.LivingEntity;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import thunder.hack.core.manager.client.ModuleManager;
import thunder.hack.features.modules.Module;
import thunder.hack.setting.Setting;
import thunder.hack.utility.render.Render3DEngine;

import java.awt.Color;

/** CroxyWare ElytraTarget manevrasi (uzaklas / saldir), 1.21 (Yarn) uyarlamasi. */
public class ElytraTarget extends Module {
    private final Setting<Float> range = new Setting<>("Detection range", 30.0F, 5.0F, 100.0F);
    private final Setting<Boolean> divePass = new Setting<>("Dive pass", true);
    private final Setting<Float> passDistance = new Setting<>("Pass distance", 7.0F, 3.0F, 15.0F, v -> divePass.getValue());
    private final Setting<Boolean> render = new Setting<>("Render prediction", false);

    private final Setting<Boolean> overdrive = new Setting<>("Elytra overdrive", false);
    private final Setting<Integer> predictBps = new Setting<>("Predict from BPS", 15, 5, 30, v -> overdrive.getValue());
    private final Setting<Float> strength = new Setting<>("Prediction strength", 3.0F, 0.5F, 10.0F, v -> overdrive.getValue());

    private Vec3d point;
    private boolean attacking;
    private int side = 1, lastHurtTime, fireworkDelay;

    public ElytraTarget() {
        super("ElytraTarget", Module.Category.COMBAT);
    }

    @Override
    public void onDisable() {
        super.onDisable();
        reset();
    }

    private void reset() {
        point = null;
        attacking = false;
        lastHurtTime = 0;
    }

    @Override
    public void onUpdate() {
        if (mc.player == null || mc.world == null) return;
        if (fireworkDelay > 0) fireworkDelay--;

        LivingEntity target = Aura.target instanceof LivingEntity living ? living : null;
        if (!ModuleManager.aura.isEnabled() || target == null || !mc.player.isFallFlying()
                || mc.player.distanceTo(target) > range.getValue()) {
            reset();
            return;
        }

        Vec3d eye = mc.player.getEyePos();
        Vec3d targetEye = target.getEyePos();
        double flat = Math.hypot(targetEye.x - eye.x, targetEye.z - eye.z);

        if (!divePass.getValue() || target.isFallFlying()) {
            point = predict(target, targetEye);
        } else {
            // hedefe vurulduysa diger yandan uzaklas
            if (target.hurtTime > lastHurtTime) {
                side = -side;
                attacking = false;
                point = null;
            }
            if (mc.player.horizontalCollision) {
                attacking = false;
                point = null;
                firework();
            }

            if (attacking) {
                point = targetEye;
                if (flat <= passDistance.getValue() * 0.6) {
                    attacking = false;
                    point = null;
                }
            } else {
                if (point == null || eye.distanceTo(point) < 2.5 || !isFree(point)) {
                    point = findEscape(eye, targetEye, target);
                }
                if (flat > passDistance.getValue()) {
                    attacking = true;
                    firework();
                }
            }
        }
        lastHurtTime = target.hurtTime;

        if (point != null) look(eye, point);
    }

    /** Hizli giden hedefin onune nisan alir. */
    private Vec3d predict(LivingEntity target, Vec3d eye) {
        if (!overdrive.getValue()) return eye;
        Vec3d move = new Vec3d(target.getX() - target.prevX, target.getY() - target.prevY, target.getZ() - target.prevZ);
        if (move.length() * 20.0 < predictBps.getValue()) return eye;
        return eye.add(move.multiply(strength.getValue()));
    }

    private void firework() {
        if (fireworkDelay > 0 || !ModuleManager.elytraHelper.isEnabled()) return;
        ModuleManager.elytraHelper.useFirework();
        fireworkDelay = 5;
    }

    /** Hedefin gerisinde, yukarida ve bos bir nokta secer. */
    private Vec3d findEscape(Vec3d eye, Vec3d targetEye, LivingEntity target) {
        Vec3d velocity = target.getVelocity();
        Vec3d back = new Vec3d(-velocity.x, 0.0, -velocity.z);
        if (back.lengthSquared() < 0.001) back = new Vec3d(eye.x - targetEye.x, 0.0, eye.z - targetEye.z);
        if (back.lengthSquared() < 0.001) back = new Vec3d(0.0, 0.0, 1.0);
        back = back.normalize();
        Vec3d right = new Vec3d(-back.z, 0.0, back.x);

        double base = Math.max(5.0, passDistance.getValue());
        for (double distance : new double[]{base, base + 2.5, base + 5.0}) {
            double height = MathHelper.clamp(distance * 0.5, 1.5, 4.0);
            Vec3d[] offsets = {
                    back.multiply(distance).add(right.multiply(side * distance * 0.5)),
                    right.multiply(side * distance),
                    back.multiply(distance),
                    right.multiply(-side * distance)
            };
            for (Vec3d offset : offsets) {
                Vec3d candidate = targetEye.add(offset.x, height, offset.z);
                if (isPathFree(eye, candidate)) return candidate;
            }
        }
        return eye.add(back.x * 2.0, 2.0, back.z * 2.0);
    }

    private boolean isPathFree(Vec3d from, Vec3d to) {
        Vec3d delta = to.subtract(from);
        int steps = Math.max(2, (int) Math.ceil(delta.length() / 0.4));
        for (int i = 1; i <= steps; i++) {
            if (!isFree(from.add(delta.multiply((double) i / steps)))) return false;
        }
        return true;
    }

    private boolean isFree(Vec3d pos) {
        Vec3d offset = pos.subtract(mc.player.getEyePos());
        Box box = mc.player.getBoundingBox().offset(offset).expand(0.3);
        if (!mc.world.isSpaceEmpty(mc.player, box) || mc.world.containsFluid(box)) return false;
        return BlockPos.stream(box).noneMatch(p -> {
            var state = mc.world.getBlockState(p);
            return state.isIn(BlockTags.LEAVES) || Registries.BLOCK.getId(state.getBlock()).getPath().contains("glass");
        });
    }

    private void look(Vec3d from, Vec3d to) {
        Vec3d d = to.subtract(from);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));
        mc.player.setYaw(mc.player.getYaw() + MathHelper.wrapDegrees(yaw - mc.player.getYaw()));
        mc.player.setPitch(MathHelper.clamp(pitch, -90.0F, 90.0F));
    }

    @Override
    public void onRender3D(MatrixStack stack) {
        if (!render.getValue() || point == null) return;
        Box box = new Box(point.x - 0.3, point.y - 0.3, point.z - 0.3, point.x + 0.3, point.y + 0.3, point.z + 0.3);
        Render3DEngine.drawFilledBox(stack, box, new Color(255, 255, 255, 120));
        Render3DEngine.drawBoxOutline(box, Color.WHITE, 2.0F);
    }
}
