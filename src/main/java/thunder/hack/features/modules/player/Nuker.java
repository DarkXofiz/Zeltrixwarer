package thunder.hack.features.modules.player;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.block.BlockState;
import net.minecraft.registry.Registries;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import thunder.hack.core.manager.player.PlayerManager;
import thunder.hack.events.impl.EventAttackBlock;
import thunder.hack.events.impl.EventHandleBlockBreaking;
import thunder.hack.events.impl.EventSync;
import thunder.hack.features.modules.Module;
import thunder.hack.setting.Setting;

/**
 * Nuker: breaks the blocks around you inside a radius and height window. Ported from Sculk (originally from Nursultan's Nuker).
 * 3x3 Mode: every chosen block also takes the 3x3 layer around it (the plane facing you) in the same pass.
 */
public final class Nuker extends Module {
   private final Setting<Trigger> trigger = new Setting<>("Trigger", Trigger.OnBreak);
   private final Setting<Float> radius = new Setting<>("Radius", 4.0F, 1.0F, 6.0F, v -> this.trigger.getValue() == Trigger.Radius);
   private final Setting<Integer> minHeight = new Setting<>("Min Height", 0, -4, 4, v -> this.trigger.getValue() == Trigger.Radius);
   private final Setting<Integer> maxHeight = new Setting<>("Max Height", 2, -4, 6, v -> this.trigger.getValue() == Trigger.Radius);
   private final Setting<Boolean> area3x3 = new Setting<>("3x3 Mode", true);
   private final Setting<Boolean> area16 = new Setting<>("16x16 Mode", false, v -> this.trigger.getValue() == Trigger.OnBreak);
   private final Setting<Boolean> protectFloor = new Setting<>("Protect Floor", true);
   private final Setting<Integer> perTick = new Setting<>("Blocks Per Tick", 9, 1, 32);
   private final Setting<Boolean> onlyAllowed = new Setting<>("Only Allowed Blocks", false);
   private final Setting<String> allowed = new Setting<>("Allowed Blocks", "stone,dirt,cobblestone", v -> this.onlyAllowed.getValue());
   private final Setting<Boolean> rotate = new Setting<>("Rotate", false);
   private final Setting<Boolean> swing = new Setting<>("Swing", true);
   private final Setting<Protection> protection = new Setting<>("Protection", Protection.Off);
   private final Setting<Integer> aimSpeed = new Setting<>("Aim Speed", 35, 5, 180, v -> this.protection.getValue() != Protection.Off);
   private final Setting<Integer> extraDelay = new Setting<>("Extra Delay", 0, 0, 10, v -> this.protection.getValue() != Protection.Off);
   /** Survival only: blocks of the current group that still need real mining progress, in mining order. */
   private final List<BlockPos> queue = new ArrayList<>();
   /** OnBreak, Protection Off: blocks that break instantly (creative / fast tool), sent in per-tick batches. */
   private final List<BlockPos> rapid = new ArrayList<>();
   /** OnBreak: the rest of the 3x3 / 16x16 area, released in chunks as blocks come into reach. */
   private final List<BlockPos> pending = new ArrayList<>();
   private int pendingIdle;
   private BlockPos current;
   private int delay;
   private int aimTicks;
   /** OnBreak: block (and face) the player is currently mining, armed before the click is processed. */
   private BlockPos watch;
   private Direction watchSide;
   private int idleTicks;

   public enum Trigger {
      OnBreak,
      Radius
   }

   /** Reach cap and pacing per preset. Values are untuned guesses, not measured against the real anticheats. */
   public enum Protection {
      Off(0.0, 0, 0),
      Grim(4.0, 0, 0),
      Matrix(3.5, 1, 1);

      private final double reach;
      private final int minDelay;
      private final int jitter;

      Protection(double reach, int minDelay, int jitter) {
         this.reach = reach;
         this.minDelay = minDelay;
         this.jitter = jitter;
      }
   }

   private record Aim(Vec3d point, Direction side, boolean onTarget) {
   }

   private record Scan(Vec3d eye, double reach, int feetY, int low, int high, Set<String> whitelist, int floorY) {
   }

   /** Silent (packet-only) rotation the server sees; the camera stays free. */
   private float virtYaw;
   private float virtPitch;
   private boolean virtActive;
   /** Ticks the silent rotation stays alive after it was last set. */
   private int virtTtl;
   /** True while the Nuker itself calls the interaction manager, so its own clicks do not re-arm {@link #watch}. */
   private boolean selfAction;

   private record Rot(float yaw, float pitch) {
   }

   public Nuker() {
      super("Nuker", Module.Category.PLAYER);
   }

   @Override
   public void onEnable() {
      this.resetState();
   }

   @Override
   public void onDisable() {
      this.resetState();
      if (mc != null && mc.interactionManager != null) {
         mc.interactionManager.cancelBlockBreaking();
      }
   }

   private void resetState() {
      this.watch = null;
      this.watchSide = null;
      this.queue.clear();
      this.rapid.clear();
      this.pending.clear();
      this.current = null;
      this.delay = 0;
      this.aimTicks = 0;
      this.idleTicks = 0;
      this.pendingIdle = 0;
      this.virtActive = false;
      this.virtTtl = 0;
   }

   /** True while the Nuker is mining a queued block; the client's own LMB handling must stay out of the way then. */
   public boolean ownsBreaking() {
      return this.isEnabled() && (!this.queue.isEmpty() || !this.rapid.isEmpty()) && mc != null && mc.currentScreen == null;
   }

   @EventHandler
   public void onHandleBlockBreaking(EventHandleBlockBreaking event) {
      if (!fullNullCheck() && this.ownsBreaking()) {
         event.cancel();
      }
   }

   /** Runs before the client processes the click, so the block is still there when it gets armed. */
   @EventHandler
   public void onAttackBlock(EventAttackBlock event) {
      if (this.selfAction || fullNullCheck() || mc.currentScreen != null) {
         return;
      }

      if (this.trigger.getValue() != Trigger.OnBreak || !this.queue.isEmpty()) {
         return;
      }

      BlockPos pos = event.getBlockPos();
      if (pos != null && !mc.world.getBlockState(pos).isAir()) {
         this.watch = pos;
         this.watchSide = event.getEnumFacing();
      }
   }

   /** Applies the silent rotation to the movement packet of this tick and restores the real one afterwards. */
   @EventHandler(priority = -50)
   public void onSync(EventSync event) {
      if (!this.virtActive || fullNullCheck()) {
         return;
      }

      float prevYaw = mc.player.getYaw();
      float prevPitch = mc.player.getPitch();
      Runnable previous = event.getPostAction();
      mc.player.setYaw(this.virtYaw);
      mc.player.setPitch(this.virtPitch);
      event.addPostAction(() -> {
         if (mc.player != null) {
            mc.player.setYaw(prevYaw);
            mc.player.setPitch(prevPitch);
         }

         if (previous != null) {
            previous.run();
         }
      });
   }

   private float curYaw() {
      return this.virtActive ? this.virtYaw : mc.player.getYaw();
   }

   private float curPitch() {
      return this.virtActive ? this.virtPitch : mc.player.getPitch();
   }

   private void setVirt(float yaw, float pitch) {
      this.virtYaw = yaw;
      this.virtPitch = MathHelper.clamp(pitch, -90.0F, 90.0F);
      this.virtActive = true;
      this.virtTtl = 3;
   }

   private Rot direction(Vec3d point) {
      float[] angle = PlayerManager.calcAngle(mc.player.getEyePos(), point);
      return new Rot(angle[0], angle[1]);
   }

   private static Vec3d lookVec(float yaw, float pitch) {
      float f = pitch * 0.017453292F;
      float g = -yaw * 0.017453292F;
      float h = MathHelper.cos(g);
      float i = MathHelper.sin(g);
      float j = MathHelper.cos(f);
      float k = MathHelper.sin(f);
      return new Vec3d(i * j, -k, h * j);
   }

   private boolean attack(BlockPos pos, Direction side) {
      this.selfAction = true;
      try {
         return mc.interactionManager.attackBlock(pos, side);
      } finally {
         this.selfAction = false;
      }
   }

   private boolean progress(BlockPos pos, Direction side) {
      this.selfAction = true;
      try {
         return mc.interactionManager.updateBlockBreakingProgress(pos, side);
      } finally {
         this.selfAction = false;
      }
   }

   @Override
   public void onUpdate() {
      if (fullNullCheck() || mc.interactionManager == null) {
         this.queue.clear();
         this.rapid.clear();
         this.pending.clear();
         this.current = null;
         return;
      }

      if (this.virtActive && --this.virtTtl <= 0) {
         this.virtActive = false;
      }

      if (this.trigger.getValue() == Trigger.OnBreak) {
         if (!mc.options.attackKey.isPressed()) {
            if (++this.idleTicks > 10 && this.queue.isEmpty()) {
               this.watch = null;
            }
         } else {
            this.idleTicks = 0;
         }
      }

      if (mc.currentScreen != null || mc.player.isSpectator()) {
         return;
      }

      Scan scan = this.scan();
      boolean acted;
      boolean guarded = this.protection.getValue() != Protection.Off;
      boolean creativeNow = mc.interactionManager.getCurrentGameMode().isCreative();
      if (this.trigger.getValue() == Trigger.OnBreak) {
         acted = this.tickOnBreak(scan, creativeNow);
      } else if (guarded) {
         acted = this.tickProtected(scan, true);
      } else if (creativeNow) {
         this.queue.clear();
         acted = this.tickCreative(scan);
      } else {
         acted = this.tickSurvival(scan, true);
      }

      if (acted && (guarded || this.swing.getValue())) {
         mc.player.swingHand(Hand.MAIN_HAND);
      }
   }

   /**
    * OnBreak: waits until the block you were mining is gone, then takes the 3x3 (or 16x16) area around it in the
    * plane you were facing. The area is released in chunks of blocks that are in reach (and visible, with
    * Protection on); the rest waits until you walk closer. Reach is never exceeded, so the server accepts every break.
    */
   private boolean tickOnBreak(Scan scan, boolean creative) {
      boolean acted = false;
      if (this.watch != null && mc.world.getBlockState(this.watch).isAir()) {
         BlockPos broken = this.watch;
         Direction side = this.watchSide != null ? this.watchSide : this.faceToward(broken);
         this.watch = null;
         this.pending.clear();
         this.pending.addAll(this.ring(broken, side.getAxis(), scan));
         this.pendingIdle = 0;
      }

      this.dispatchPending(scan, creative);
      if (this.protection.getValue() != Protection.Off) {
         acted = this.tickProtected(scan, false);
      } else if (!this.rapid.isEmpty()) {
         acted = this.drainRapid(scan);
      } else if (!creative) {
         acted = this.tickSurvival(scan, false);
      }

      return acted;
   }

   /** Blocks of the plane around {@code center} (16x16 or 3x3, center excluded) that may be broken at all, reach aside. */
   private List<BlockPos> ring(BlockPos center, Direction.Axis axis, Scan scan) {
      int lo;
      int hi;
      if (this.area16.getValue()) {
         lo = -8;
         hi = 7;
      } else if (this.area3x3.getValue()) {
         lo = -1;
         hi = 1;
      } else {
         return new ArrayList<>();
      }

      List<BlockPos> out = new ArrayList<>();
      for (int a = lo; a <= hi; a++) {
         for (int b = lo; b <= hi; b++) {
            if (a == 0 && b == 0) {
               continue;
            }

            BlockPos pos = switch (axis) {
               case X -> center.add(0, a, b);
               case Y -> center.add(a, 0, b);
               case Z -> center.add(a, b, 0);
            };
            if (this.eligible(pos, scan, false)) {
               out.add(pos);
            }
         }
      }

      return out;
   }

   /** Moves the nearest in-reach blocks of the pending area into the work queues, one chunk at a time. */
   private void dispatchPending(Scan scan, boolean creative) {
      if (this.pending.isEmpty()) {
         return;
      }

      this.pending.removeIf(pos -> !this.eligible(pos, scan, false));
      if (!this.queue.isEmpty() || !this.rapid.isEmpty()) {
         return;
      }

      if (++this.pendingIdle > 200) {
         this.pending.clear();
         return;
      }

      boolean guarded = this.protection.getValue() != Protection.Off;
      List<BlockPos> chunk = new ArrayList<>();
      for (BlockPos pos : this.pending) {
         if (this.eligible(pos, scan) && (!guarded || this.aim(pos, scan) != null)) {
            chunk.add(pos);
         }
      }

      if (chunk.isEmpty()) {
         return;
      }

      chunk.sort(Comparator.comparingDouble(p -> Vec3d.ofCenter(p).squaredDistanceTo(scan.eye())));
      List<BlockPos> take = new ArrayList<>(chunk.subList(0, Math.min(9, chunk.size())));
      this.pending.removeAll(take);
      this.pendingIdle = 0;
      this.startGroup(take, creative);
   }

   /** Hands a chunk to the right path. Instant-break blocks go to the batch list, everything else is mined in turn. */
   private boolean startGroup(List<BlockPos> group, boolean creative) {
      if (group.isEmpty()) {
         return false;
      }

      if (this.protection.getValue() != Protection.Off) {
         this.queue.addAll(group);
         return false;
      }

      for (BlockPos pos : group) {
         BlockState state = mc.world.getBlockState(pos);
         boolean instant = creative || state.calcBlockBreakingDelta(mc.player, mc.world, pos) >= 1.0F;
         if (instant) {
            this.rapid.add(pos);
         } else {
            this.queue.add(pos);
         }
      }

      return true;
   }

   /** Sends up to "Blocks Per Tick" instant breaks; survival mining of the queue waits until the batch list is empty. */
   private boolean drainRapid(Scan scan) {
      this.rapid.removeIf(pos -> !this.eligible(pos, scan));
      int budget = this.perTick.getValue();
      boolean acted = false;
      while (budget-- > 0 && !this.rapid.isEmpty()) {
         BlockPos pos = this.rapid.remove(0);
         this.attack(pos, this.faceToward(pos));
         acted = true;
      }

      return acted;
   }

   /** Creative: every block dies on the first attack packet; "Blocks Per Tick" limits how many go out per tick. */
   private boolean tickCreative(Scan scan) {
      List<BlockPos> targets = this.collect(scan);
      if (targets.isEmpty()) {
         this.stopMining();
         return false;
      }

      Set<BlockPos> done = new HashSet<>();
      int budget = this.perTick.getValue();
      int count = 0;
      for (BlockPos center : targets) {
         if (count >= budget) {
            break;
         }

         if (done.contains(center)) {
            continue;
         }

         if (count == 0 && this.rotate.getValue()) {
            this.lookAt(center);
         }

         for (BlockPos pos : this.group(center, scan)) {
            if (count >= budget) {
               break;
            }

            if (done.add(pos)) {
               this.attack(pos, this.faceToward(pos));
               count++;
            }
         }

         this.current = center;
      }

      return count > 0;
   }

   /**
    * Survival: only one block can be mined at a time on a vanilla-validated server, so a group is mined as a queue
    * and the target stays the same until it is gone (no progress resets). Blocks that break instantly with the
    * current tool are taken in the same tick, which is the only extra speed the server accepts without ghost blocks.
    */
   private boolean tickSurvival(Scan scan, boolean autoFill) {
      this.queue.removeIf(pos -> !this.eligible(pos, scan));
      boolean acted = false;

      if (this.queue.isEmpty()) {
         if (!autoFill) {
            this.current = null;
            return false;
         }

         List<BlockPos> targets = this.collect(scan);
         if (targets.isEmpty()) {
            this.stopMining();
            return false;
         }

         BlockPos center = targets.get(0);
         if (this.rotate.getValue()) {
            this.lookAt(center);
         }

         for (BlockPos pos : this.group(center, scan)) {
            BlockState state = mc.world.getBlockState(pos);
            if (this.area3x3.getValue() && state.calcBlockBreakingDelta(mc.player, mc.world, pos) >= 1.0F) {
               this.attack(pos, this.faceToward(pos));
               acted = true;
            } else {
               this.queue.add(pos);
            }
         }
      }

      if (!this.queue.isEmpty()) {
         BlockPos head = this.queue.get(0);
         if (this.rotate.getValue()) {
            this.lookAt(head);
         }

         this.progress(head, this.faceToward(head));
         this.current = head;
         acted = true;
      }

      return acted;
   }

   private void stopMining() {
      this.virtActive = false;
      if (this.current != null) {
         mc.interactionManager.cancelBlockBreaking();
         this.current = null;
      }

      this.queue.clear();
      this.rapid.clear();
      this.pending.clear();
      this.delay = 0;
      this.aimTicks = 0;
   }

   /**
    * Protection modes: one block at a time, only blocks with a visible face, the rotation is turned there first
    * (GCD-snapped, speed limited) and the break starts only on a tick where the current look ray already hits the
    * block, so the server has seen the rotation before the dig packet. The swing follows every break tick.
    */
   private boolean tickProtected(Scan scan, boolean autoFill) {
      if (this.delay > 0) {
         this.delay--;
         return false;
      }

      BlockPos prevHead = this.queue.isEmpty() ? null : this.queue.get(0);
      this.queue.removeIf(pos -> !this.eligible(pos, scan));
      if (prevHead != null && (this.queue.isEmpty() || !this.queue.get(0).equals(prevHead))) {
         this.aimTicks = 0;
         this.delay = this.rollDelay();
         if (this.delay > 0) {
            this.delay--;
            return false;
         }
      }

      if (this.queue.isEmpty() && !autoFill) {
         this.current = null;
         this.aimTicks = 0;
         return false;
      }

      if (this.queue.isEmpty()) {
         BlockPos center = null;
         for (BlockPos target : this.collect(scan)) {
            if (this.aim(target, scan) != null) {
               center = target;
               break;
            }
         }

         if (center == null) {
            this.stopMining();
            return false;
         }

         this.queue.addAll(this.group(center, scan));
      }

      BlockPos head = this.queue.get(0);
      Aim aim = this.aim(head, scan);
      if (aim == null || ++this.aimTicks > 40) {
         this.queue.remove(0);
         this.aimTicks = 0;
         return false;
      }

      if (!aim.onTarget()) {
         this.rotateToward(aim.point());
         return false;
      }

      this.setVirt(this.curYaw(), this.curPitch());

      if (mc.interactionManager.getCurrentGameMode().isCreative()) {
         this.attack(head, aim.side());
         this.queue.remove(0);
         this.aimTicks = 0;
         this.delay = this.rollDelay();
      } else {
         this.progress(head, aim.side());
         this.current = head;
      }

      return true;
   }

   private int rollDelay() {
      Protection mode = this.protection.getValue();
      int jitter = mode.jitter > 0 ? ThreadLocalRandom.current().nextInt(mode.jitter + 1) : 0;
      return mode.minDelay + this.extraDelay.getValue() + jitter;
   }

   private BlockHitResult cast(Vec3d from, Vec3d to) {
      BlockHitResult hit = mc.world.raycast(
         new RaycastContext(from, to, RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, mc.player)
      );
      return hit.getType() == HitResult.Type.BLOCK ? hit : null;
   }

   /**
    * Finds a point on a visible face of the block. If the current look ray already hits the block that wins
    * (onTarget); otherwise the sample point that needs the smallest turn is returned. Null = not visible in reach.
    */
   private Aim aim(BlockPos pos, Scan scan) {
      Vec3d eye = scan.eye();
      Vec3d look = lookVec(this.curYaw(), this.curPitch());
      BlockHitResult now = this.cast(eye, eye.add(look.multiply(scan.reach() + 0.5)));
      if (now != null && now.getBlockPos().equals(pos) && now.getPos().distanceTo(eye) <= scan.reach()) {
         return new Aim(now.getPos(), now.getSide(), true);
      }

      Vec3d center = Vec3d.ofCenter(pos);
      double[][] samples = {{0.0, 0.0}, {0.25, 0.25}, {-0.25, 0.25}, {0.25, -0.25}, {-0.25, -0.25}};
      Aim best = null;
      double bestAngle = Double.MAX_VALUE;
      for (Direction face : Direction.values()) {
         Vec3d normal = new Vec3d(face.getOffsetX(), face.getOffsetY(), face.getOffsetZ());
         if (normal.dotProduct(eye.subtract(center)) <= 0.0) {
            continue;
         }

         Vec3d u;
         Vec3d v;
         switch (face.getAxis()) {
            case X -> {
               u = new Vec3d(0.0, 1.0, 0.0);
               v = new Vec3d(0.0, 0.0, 1.0);
            }
            case Y -> {
               u = new Vec3d(1.0, 0.0, 0.0);
               v = new Vec3d(0.0, 0.0, 1.0);
            }
            default -> {
               u = new Vec3d(1.0, 0.0, 0.0);
               v = new Vec3d(0.0, 1.0, 0.0);
            }
         }

         Vec3d faceCenter = center.add(normal.multiply(0.5));
         for (double[] s : samples) {
            Vec3d point = faceCenter.add(u.multiply(s[0])).add(v.multiply(s[1]));
            Vec3d dir = point.subtract(eye).normalize();
            BlockHitResult hit = this.cast(eye, point.add(dir.multiply(0.1)));
            if (hit == null || !hit.getBlockPos().equals(pos) || hit.getPos().distanceTo(eye) > scan.reach()) {
               continue;
            }

            Rot want = this.direction(hit.getPos());
            double dYaw = MathHelper.wrapDegrees(want.yaw() - this.curYaw());
            double dPitch = want.pitch() - this.curPitch();
            double angle = Math.hypot(dYaw, dPitch);
            if (angle < bestAngle) {
               bestAngle = angle;
               best = new Aim(hit.getPos(), hit.getSide(), false);
            }
         }
      }

      return best;
   }

   private void rotateToward(Vec3d point) {
      Rot want = this.direction(point);
      float curYaw = this.curYaw();
      float curPitch = this.curPitch();
      float dYaw = MathHelper.wrapDegrees(want.yaw() - curYaw);
      float dPitch = want.pitch() - curPitch;
      float dist = (float)Math.hypot(dYaw, dPitch);
      float max = this.aimSpeed.getValue();
      if (dist > max) {
         float k = max / dist;
         dYaw *= k;
         dPitch *= k;
      }

      float sens = mc.options.getMouseSensitivity().getValue().floatValue();
      float f = sens * 0.6F + 0.2F;
      float gcd = Math.max(0.0001F, f * f * f * 8.0F * 0.15F);
      this.setVirt(curYaw + this.snap(dYaw, gcd), curPitch + this.snap(dPitch, gcd));
   }

   private float snap(float delta, float gcd) {
      int steps = Math.round(delta / gcd);
      if (steps == 0 && Math.abs(delta) > gcd * 0.1F) {
         steps = delta > 0.0F ? 1 : -1;
      }

      return steps * gcd;
   }

   private Scan scan() {
      boolean onBreak = this.trigger.getValue() == Trigger.OnBreak;
      double reach = mc.player.getBlockInteractionRange();
      if (!onBreak) {
         reach = Math.min(reach, this.radius.getValue());
      }

      Protection mode = this.protection.getValue();
      if (mode != Protection.Off) {
         reach = Math.min(reach, mode.reach);
      }

      int low = onBreak ? -100000 : (int)Math.min(this.minHeight.getValue(), this.maxHeight.getValue());
      int high = onBreak ? 100000 : (int)Math.max(this.minHeight.getValue(), this.maxHeight.getValue());
      Set<String> whitelist = this.onlyAllowed.getValue() ? this.parseAllowed() : null;
      int floorY = Integer.MIN_VALUE;
      if (this.protectFloor.getValue()) {
         floorY = mc.player.isOnGround()
            ? (int)Math.floor(mc.player.getY() - 1.0E-4)
            : mc.player.getBlockPos().getY() - 1;
      }

      return new Scan(mc.player.getEyePos(), reach, mc.player.getBlockPos().getY(), low, high, whitelist, floorY);
   }

   /** Single rule for "may the Nuker touch this block right now"; used for targets, 3x3 neighbours and queue pruning. */
   private boolean eligible(BlockPos pos, Scan scan) {
      return this.eligible(pos, scan, true);
   }

   private boolean eligible(BlockPos pos, Scan scan, boolean checkReach) {
      if (pos.getY() <= scan.floorY()) {
         return false;
      }

      if (mc.world.isOutOfHeightLimit(pos) || !mc.world.getWorldBorder().contains(pos)) {
         return false;
      }

      int dy = pos.getY() - scan.feetY();
      if (dy < scan.low() || dy > scan.high()) {
         return false;
      }

      if (checkReach && Vec3d.ofCenter(pos).distanceTo(scan.eye()) > scan.reach()) {
         return false;
      }

      BlockState state = mc.world.getBlockState(pos);
      if (state.isAir() || !state.getFluidState().isEmpty()) {
         return false;
      }

      if (state.getHardness(mc.world, pos) < 0.0F) {
         return false;
      }

      if (scan.whitelist() != null) {
         String id = Registries.BLOCK.getId(state.getBlock()).getPath();
         return scan.whitelist().contains(id);
      }

      return true;
   }

   /** The block itself first, then (3x3 Mode) its eligible neighbours in the plane facing the player, nearest first. */
   private List<BlockPos> group(BlockPos center, Scan scan) {
      List<BlockPos> out = new ArrayList<>(9);
      out.add(center);
      if (this.area3x3.getValue()) {
         out.addAll(this.neighbours(center, this.faceToward(center).getAxis(), scan));
      }

      return out;
   }

   /** The up to 8 blocks around {@code center} in the plane perpendicular to {@code axis}, nearest first. */
   private List<BlockPos> neighbours(BlockPos center, Direction.Axis axis, Scan scan) {
      List<BlockPos> out = new ArrayList<>(8);
      for (int a = -1; a <= 1; a++) {
         for (int b = -1; b <= 1; b++) {
            if (a == 0 && b == 0) {
               continue;
            }

            BlockPos pos = switch (axis) {
               case X -> center.add(0, a, b);
               case Y -> center.add(a, 0, b);
               case Z -> center.add(a, b, 0);
            };
            if (this.eligible(pos, scan) && (this.protection.getValue() == Protection.Off || this.aim(pos, scan) != null)) {
               out.add(pos);
            }
         }
      }

      out.sort(Comparator.comparingDouble(p -> Vec3d.ofCenter(p).squaredDistanceTo(scan.eye())));
      return out;
   }

   private List<BlockPos> collect(Scan scan) {
      List<BlockPos> out = new ArrayList<>();
      int r = (int)Math.ceil(scan.reach());
      BlockPos feet = mc.player.getBlockPos();
      for (int dx = -r; dx <= r; dx++) {
         for (int dy = scan.low(); dy <= scan.high(); dy++) {
            for (int dz = -r; dz <= r; dz++) {
               BlockPos pos = feet.add(dx, dy, dz);
               if (this.eligible(pos, scan)) {
                  out.add(pos);
               }
            }
         }
      }

      out.sort(Comparator.comparingDouble(p -> Vec3d.ofCenter(p).squaredDistanceTo(scan.eye())));
      return out;
   }

   private Set<String> parseAllowed() {
      Set<String> ids = new HashSet<>();
      for (String part : this.allowed.getValue().split(",")) {
         String id = part.trim().toLowerCase(Locale.ROOT);
         if (id.startsWith("minecraft:")) {
            id = id.substring("minecraft:".length());
         }

         if (!id.isEmpty()) {
            ids.add(id);
         }
      }

      return ids;
   }

   private Direction faceToward(BlockPos pos) {
      Vec3d eye = mc.player.getEyePos();
      Vec3d center = Vec3d.ofCenter(pos);
      return Direction.getFacing((float)(eye.x - center.x), (float)(eye.y - center.y), (float)(eye.z - center.z));
   }

   private void lookAt(BlockPos pos) {
      // silent: only the movement packet carries the aim, camera and mouse stay free
      Rot wanted = this.direction(Vec3d.ofCenter(pos));
      float curYaw = this.curYaw();
      float yaw = curYaw + MathHelper.wrapDegrees(wanted.yaw() - curYaw);
      this.setVirt(yaw, wanted.pitch());
   }
}
