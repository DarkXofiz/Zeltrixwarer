package thunder.hack.features.modules.combat;

import meteordevelopment.orbit.EventHandler;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.Monster;
import net.minecraft.entity.passive.AnimalEntity;
import net.minecraft.entity.passive.MerchantEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.util.Hand;
import net.minecraft.util.UseAction;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import thunder.hack.core.Core;
import thunder.hack.core.Managers;
import thunder.hack.core.manager.client.ModuleManager;
import thunder.hack.events.impl.EventPostSync;
import thunder.hack.events.impl.EventSync;
import thunder.hack.events.impl.PlayerUpdateEvent;
import thunder.hack.features.modules.Module;
import thunder.hack.setting.Setting;
import thunder.hack.utility.player.InventoryUtility;

/** CroxyWare AttackAura temel alinarak yazilan sade aura (duz rotasyon). */
public class Aura extends Module {
    public final Setting<Float> attackRange = new Setting<>("Attack distance", 3.0F, 1.0F, 6.0F);
    public final Setting<Float> radius = new Setting<>("Radius distance", 1.0F, 0.0F, 6.0F);
    public final Setting<AttackStyle> style = new Setting<>("Attack style", AttackStyle.Modern);
    public final Setting<Integer> clickRate = new Setting<>("Click rate", 10, 1, 20, v -> style.getValue() == AttackStyle.Legacy);
    public final Setting<Sort> sort = new Setting<>("Sort by", Sort.Distance);
    public final Setting<Integer> fov = new Setting<>("Field of view", 180, 1, 180);

    public final Setting<Boolean> players = new Setting<>("Players", true);
    public final Setting<Boolean> naked = new Setting<>("Naked", true);
    public final Setting<Boolean> mobs = new Setting<>("Mobs", false);
    public final Setting<Boolean> animals = new Setting<>("Animals", false);
    public final Setting<Boolean> villagers = new Setting<>("Villagers", false);
    public final Setting<Boolean> friends = new Setting<>("Friends", false);
    public final Setting<Boolean> invisible = new Setting<>("Invisible", true);

    public final Setting<Float> yawSpeed = new Setting<>("Yaw speed", 90.0F, 1.0F, 180.0F);
    public final Setting<Float> pitchSpeed = new Setting<>("Pitch speed", 45.0F, 1.0F, 90.0F);
    public final Setting<Float> elytraYawSpeed = new Setting<>("Yaw speed (Elytra)", 180.0F, 1.0F, 180.0F);
    public final Setting<Float> elytraPitchSpeed = new Setting<>("Pitch speed (Elytra)", 90.0F, 1.0F, 90.0F);
    public final Setting<Boolean> elytraTarget = new Setting<>("Elytra rotation", false);

    public final Setting<Boolean> critsOnly = new Setting<>("Crits only", false);
    public final Setting<Boolean> onlyJumping = new Setting<>("Only while jumping", true, v -> critsOnly.getValue());
    public final Setting<Boolean> aimCheck = new Setting<>("Aim check", true);
    public final Setting<Boolean> throughWalls = new Setting<>("Ignore walls", false);
    public final Setting<Boolean> resetSprint = new Setting<>("Reset sprint", true);
    public final Setting<Boolean> breakShield = new Setting<>("Break shield", true);
    public final Setting<Boolean> pauseEating = new Setting<>("Don't hit while eating", true);
    public final Setting<Boolean> randomize = new Setting<>("Randomize hits", false);
    public final Setting<Boolean> tpsSync = new Setting<>("TPS sync", false);
    public final Setting<Boolean> deathDisable = new Setting<>("Disable after death", true);

    public final Setting<Boolean> pressShield = new Setting<>("Press shield", false);
    public final Setting<Boolean> critsInWater = new Setting<>("Crits in water", true, v -> critsOnly.getValue());
    public final Setting<Boolean> aimAssist = new Setting<>("Aim Assist", false);
    public final Setting<Float> yawAssist = new Setting<>("Yaw assist", 10.0F, 1.0F, 45.0F, v -> aimAssist.getValue());
    public final Setting<Float> pitchAssist = new Setting<>("Pitch assist", 5.0F, 1.0F, 45.0F, v -> aimAssist.getValue());

    private boolean shieldHeld;

    // diger siniflar (Rotations, mixin'ler) bu alanlari okuyor
    public final Setting<Mode> rotationMode = new Setting<>("RotationMode", Mode.Track, v -> false);
    public final Setting<Switch> switchMode = new Setting<>("AutoWeapon", Switch.None, v -> false);
    public static Entity target;
    public float rotationYaw, rotationPitch;
    public Box resolvedBox;

    private long nextClick;
    private int delay;

    public Aura() {
        super("Aura", Module.Category.COMBAT);
    }

    @Override
    public void onEnable() {
        target = null;
        delay = 0;
        if (mc.player != null) {
            rotationYaw = mc.player.getYaw();
            rotationPitch = mc.player.getPitch();
        }
    }

    @Override
    public void onDisable() {
        super.onDisable();
        target = null;
        releaseShield();
    }

    @EventHandler
    public void onUpdate(PlayerUpdateEvent e) {
        if (mc.player == null || mc.world == null) return;
        if (deathDisable.getValue() && mc.player.getHealth() <= 0.0F) {
            disable();
            return;
        }
        if (delay > 0) delay--;

        target = findTarget();
        if (target == null) {
            rotationYaw = mc.player.getYaw();
            rotationPitch = mc.player.getPitch();
            releaseShield();
            return;
        }
        if (aimAssist.getValue()) {
            // gorunen kamera hedefe yavasca yaklasir
            rotationYaw = mc.player.getYaw();
            rotationPitch = mc.player.getPitch();
        }
        rotate();
        if (aimAssist.getValue()) {
            mc.player.setYaw(rotationYaw);
            mc.player.setPitch(rotationPitch);
        }
        holdShield();
    }

    @EventHandler
    public void onSync(EventSync e) {
        if (target == null) return;
        mc.player.setYaw(rotationYaw);
        mc.player.setPitch(rotationPitch);
    }

    @EventHandler
    public void onPostSync(EventPostSync e) {
        if (target == null || !canAttack()) return;
        attack();
    }

    private void rotate() {
        Box box = target.getBoundingBox();
        Vec3d eye = mc.player.getEyePos();
        Vec3d point = new Vec3d(box.getCenter().x, MathHelper.clamp(eye.y, box.minY + 0.2, box.maxY - 0.2), box.getCenter().z);
        Vec3d d = point.subtract(eye);
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        float pitch = (float) -Math.toDegrees(Math.atan2(d.y, Math.hypot(d.x, d.z)));

        boolean flying = mc.player.isFallFlying();
        float maxYaw = flying ? elytraYawSpeed.getValue() : yawSpeed.getValue();
        float maxPitch = flying ? elytraPitchSpeed.getValue() : pitchSpeed.getValue();
        if (aimAssist.getValue()) {
            maxYaw = yawAssist.getValue();
            maxPitch = pitchAssist.getValue();
        }
        rotationYaw += MathHelper.clamp(MathHelper.wrapDegrees(yaw - rotationYaw), -maxYaw, maxYaw);
        rotationPitch = MathHelper.clamp(rotationPitch + MathHelper.clamp(pitch - rotationPitch, -maxPitch, maxPitch), -90.0F, 90.0F);
    }

    private boolean canAttack() {
        if (delay > 0 || mc.currentScreen != null) return false;
        if (distanceTo(target) > attackRange.getValue()) return false;

        if (pauseEating.getValue() && mc.player.isUsingItem()
                && mc.player.getActiveItem().getItem().getUseAction(mc.player.getActiveItem()) == UseAction.EAT) return false;

        if (style.getValue() == AttackStyle.Modern) {
            float tps = tpsSync.getValue() ? Managers.SERVER.getTPSFactor() : 1.0F;
            // tps dusukse bekleme suresi uzar
            float progress = mc.player.getAttackCooldownProgress(0.5F);
            if (progress < Math.min(1.0F, 0.92F * Math.max(1.0F, tps))) return false;
        } else if (System.currentTimeMillis() < nextClick) {
            return false;
        }

        if (critsOnly.getValue() && !canCrit()) return false;

        float wall = throughWalls.getValue() ? attackRange.getValue() : 0.0F;
        if (aimCheck.getValue()) {
            return Managers.PLAYER.checkRtx(rotationYaw, rotationPitch, attackRange.getValue(), wall, RayTrace.OnlyTarget);
        }
        return throughWalls.getValue() || mc.player.canSee(target);
    }

    private boolean canCrit() {
        if (onlyJumping.getValue() && !mc.options.jumpKey.isPressed()) return true;
        if (mc.player.isTouchingWater()) return critsInWater.getValue();
        if (mc.player.isClimbing() || mc.player.hasVehicle()
                || mc.player.hasStatusEffect(StatusEffects.BLINDNESS) || mc.player.isFallFlying()) return true;
        return !mc.player.isOnGround() && mc.player.fallDistance > 0.0F;
    }

    private void attack() {
        boolean sprint = resetSprint.getValue() && Core.serverSprint;
        if (sprint) sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.STOP_SPRINTING));

        int axe = -1;
        if (breakShield.getValue() && target instanceof PlayerEntity player && player.isBlocking()) {
            axe = InventoryUtility.getAxe().slot();
        }
        boolean swapped = axe >= 0 && axe < 9;
        if (swapped) sendPacket(new UpdateSelectedSlotC2SPacket(axe));

        releaseShield();
        mc.interactionManager.attackEntity(mc.player, target);
        mc.player.swingHand(Hand.MAIN_HAND);

        if (swapped) sendPacket(new UpdateSelectedSlotC2SPacket(mc.player.getInventory().selectedSlot));
        if (sprint) sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_SPRINTING));

        long interval = 1000L / clickRate.getValue();
        if (randomize.getValue()) interval += (long) (Math.random() * 40.0);
        nextClick = System.currentTimeMillis() + interval;
        delay = randomize.getValue() ? (int) (Math.random() * 3.0) : 0;
    }

    private void holdShield() {
        if (!pressShield.getValue() || !mc.player.getOffHandStack().isOf(Items.SHIELD)) {
            releaseShield();
            return;
        }
        if (!mc.player.isUsingItem()) {
            mc.interactionManager.interactItem(mc.player, Hand.OFF_HAND);
            shieldHeld = true;
        }
    }

    private void releaseShield() {
        if (shieldHeld && mc.player != null) mc.interactionManager.stopUsingItem(mc.player);
        shieldHeld = false;
    }

    private double distanceTo(Entity entity) {
        Box box = entity.getBoundingBox();
        Vec3d eye = mc.player.getEyePos();
        Vec3d closest = new Vec3d(
                MathHelper.clamp(eye.x, box.minX, box.maxX),
                MathHelper.clamp(eye.y, box.minY, box.maxY),
                MathHelper.clamp(eye.z, box.minZ, box.maxZ));
        return eye.distanceTo(closest);
    }

    private Entity findTarget() {
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (Entity entity : mc.world.getEntities()) {
            if (!(entity instanceof LivingEntity living) || !isValid(living)) continue;
            double score = switch (sort.getValue()) {
                case Distance -> distanceTo(living);
                case Health -> living.getHealth() + living.getAbsorptionAmount();
                case Armor -> living.getArmor();
                case FOV -> fovTo(living);
                case Elytra -> (hasElytra(living) ? 0.0 : 1000.0) + distanceTo(living);
            };
            if (score < bestScore) {
                best = living;
                bestScore = score;
            }
        }
        return best;
    }

    private boolean isValid(LivingEntity entity) {
        if (entity == mc.player || !entity.isAlive() || entity.getHealth() <= 0.0F || entity instanceof ArmorStandEntity) return false;
        if (distanceTo(entity) > attackRange.getValue() + radius.getValue()) return false;
        if (fovTo(entity) > fov.getValue()) return false;
        if (!invisible.getValue() && entity.isInvisible()) return false;

        if (entity instanceof PlayerEntity player) {
            if (player.isCreative() || player.isSpectator()) return false;
            if (!friends.getValue() && Managers.FRIEND.isFriend(player)) return false;
            if (!naked.getValue() && player.getArmor() == 0) return false;
            return players.getValue();
        }
        if (entity instanceof MerchantEntity) return villagers.getValue();
        if (entity instanceof AnimalEntity) return animals.getValue();
        if (entity instanceof Monster) return mobs.getValue();
        return false;
    }

    private double fovTo(Entity entity) {
        float yaw = (float) Math.toDegrees(Math.atan2(entity.getZ() - mc.player.getZ(), entity.getX() - mc.player.getX())) - 90.0F;
        return Math.abs(MathHelper.wrapDegrees(yaw - mc.player.getYaw()));
    }

    private static boolean hasElytra(LivingEntity entity) {
        return entity instanceof PlayerEntity player && player.getInventory().getArmorStack(2).isOf(Items.ELYTRA);
    }

    public enum AttackStyle { Modern, Legacy }

    public enum Sort { Distance, Health, Armor, FOV, Elytra }

    public enum Mode { Track, None }

    public enum Switch { Normal, None, Silent }

    // asagidakiler PlayerManager ve mixin'lerin derlenmesi icin gerekli
    public enum RayTrace { OFF, OnlyTarget, AllEntities }

    public enum Resolver { Off, Advantage, Predictive, BackTrack }

    public static class Position {
        private final double x, y, z;
        private int ticks;

        public Position(double x, double y, double z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public boolean shouldRemove() {
            return ticks++ > 4;
        }

        public double getX() {
            return x;
        }

        public double getY() {
            return y;
        }

        public double getZ() {
            return z;
        }
    }
}
