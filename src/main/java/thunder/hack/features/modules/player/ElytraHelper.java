package thunder.hack.features.modules.player;

import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.item.ElytraItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.c2s.play.ClientCommandC2SPacket;
import net.minecraft.network.packet.c2s.play.CloseHandledScreenC2SPacket;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import thunder.hack.features.modules.Module;
import thunder.hack.setting.Setting;
import thunder.hack.setting.impl.Bind;
import thunder.hack.utility.player.InventoryUtility;
import thunder.hack.utility.player.SearchInvResult;

import java.util.ArrayDeque;
import java.util.Deque;

/** CroxyWare ElytraHelper, 1.21 (Yarn) uyarlamasi. */
public class ElytraHelper extends Module {
    private final Setting<Boolean> autoTakeoff = new Setting<>("Auto Takeoff", false);
    private final Setting<TakeoffMode> takeoffMode = new Setting<>("Takeoff mode", TakeoffMode.Legit, v -> autoTakeoff.getValue());
    private final Setting<Bind> swapKey = new Setting<>("Swap key", new Bind(-1, false, false));
    private final Setting<Bind> fireworkKey = new Setting<>("Firework key", new Bind(-1, false, false));
    private final Setting<Boolean> legitSwap = new Setting<>("Legit swap", false);
    private final Setting<Boolean> legitUse = new Setting<>("Legit use", false);
    private final Setting<Boolean> levitation = new Setting<>("Take off with levitation", false, v -> autoTakeoff.getValue());

    private final Deque<Runnable> queue = new ArrayDeque<>();
    private boolean swapHeld, fireworkHeld, jumpOverridden;
    private int cooldown, airTicks, jumpDelay = 2, failedStarts, flightTicks;
    private boolean wasFlying;

    public static boolean swapping;
    public static long lastElytraAttackTime;
    public static ElytraHelper getInstance() { return thunder.hack.core.manager.client.ModuleManager.elytraHelper; }
    public boolean isSwingEnabled() { return false; }

    public ElytraHelper() {
        super("ElytraHelper", Module.Category.PLAYER);
    }

    @Override
    public void onUpdate() {
        if (mc.player == null || mc.world == null) return;

        if (cooldown > 0) cooldown--;
        if (!queue.isEmpty()) queue.poll().run();
        trackFlight();

        boolean swap = isDown(swapKey);
        boolean firework = isDown(fireworkKey);
        if (mc.currentScreen == null && queue.isEmpty()) {
            if (swap && !swapHeld) swapChest();
            else if (firework && !fireworkHeld) useFirework();
        }
        swapHeld = swap;
        fireworkHeld = firework;

        takeoff();
    }

    @Override
    public void onDisable() {
        super.onDisable();
        // yarim kalan islemleri tamamla, esya imlecte kalmasin
        while (mc.player != null && !queue.isEmpty()) queue.poll().run();
        queue.clear();
        releaseJump();
    }

    private boolean isDown(Setting<Bind> bind) {
        return bind.getValue().getKey() != -1 && isKeyPressed(bind.getValue().getKey());
    }

    private void trackFlight() {
        boolean flying = mc.player.isFallFlying();
        if (flying) {
            flightTicks++;
        } else {
            if (wasFlying) failedStarts = flightTicks < 10 ? failedStarts + 1 : 0;
            flightTicks = 0;
        }
        wasFlying = flying;
    }

    private boolean canTakeoff() {
        if (mc.player.isFallFlying() || mc.player.isSpectator() || mc.player.getAbilities().flying) return false;
        if (mc.player.hasVehicle() || mc.player.isClimbing() || mc.player.isTouchingWater()) return false;
        if (mc.player.hasStatusEffect(StatusEffects.LEVITATION) && !levitation.getValue()) return false;
        ItemStack chest = mc.player.getInventory().getStack(38);
        return chest.isOf(Items.ELYTRA) && ElytraItem.isUsable(chest);
    }

    private void takeoff() {
        releaseJump();
        if (!autoTakeoff.getValue() || cooldown > 0 || mc.currentScreen != null || !canTakeoff()) return;

        if (mc.player.isOnGround()) {
            airTicks = 0;
            jumpDelay = 2;
            failedStarts = 0;
            setJump(true);
            return;
        }

        airTicks++;
        if (takeoffMode.getValue() == TakeoffMode.Rage) {
            startFlying();
            return;
        }

        if (jumpDelay < 2) jumpDelay++;
        boolean roomBelow = mc.world.isSpaceEmpty(mc.player, mc.player.getBoundingBox().stretch(0.0, -0.6, 0.0));
        if (airTicks >= 1 && failedStarts < 3 && roomBelow && jumpDelay >= 2) {
            startFlying();
            jumpDelay = 0;
        }
    }

    private void startFlying() {
        sendPacket(new ClientCommandC2SPacket(mc.player, ClientCommandC2SPacket.Mode.START_FALL_FLYING));
        mc.player.startFallFlying();
    }

    private void setJump(boolean pressed) {
        mc.options.jumpKey.setPressed(pressed);
        jumpOverridden = true;
    }

    private void releaseJump() {
        if (!jumpOverridden) return;
        int code = InputUtil.fromTranslationKey(mc.options.jumpKey.getBoundKeyTranslationKey()).getCode();
        mc.options.jumpKey.setPressed(InputUtil.isKeyPressed(mc.getWindow().getHandle(), code));
        jumpOverridden = false;
    }

    private void swapChest() {
        int target = -1;
        if (mc.player.getInventory().getStack(38).isOf(Items.ELYTRA)) {
            SearchInvResult plate = InventoryUtility.findItemInInventory(Items.NETHERITE_CHESTPLATE);
            if (!plate.found()) plate = InventoryUtility.findItemInInventory(Items.DIAMOND_CHESTPLATE);
            if (plate.found()) {
                target = plate.slot();
            } else {
                for (int i = 9; i < 45; i++) {
                    if (mc.player.playerScreenHandler.getSlot(i).getStack().isEmpty()) {
                        target = i;
                        break;
                    }
                }
            }
        } else {
            SearchInvResult elytra = InventoryUtility.findItemInInventory(Items.ELYTRA);
            if (elytra.found()) target = elytra.slot();
        }
        if (target == -1) return;

        final int slot = target;
        cooldown = 5;
        run(legitSwap.getValue(),
                () -> click(slot, 0, SlotActionType.PICKUP),
                () -> click(6, 0, SlotActionType.PICKUP),
                () -> {
                    click(slot, 0, SlotActionType.PICKUP);
                    sendPacket(new CloseHandledScreenC2SPacket(mc.player.playerScreenHandler.syncId));
                });
    }

    private void useFirework() {
        if (!mc.player.isFallFlying()) return;

        if (mc.player.getOffHandStack().isOf(Items.FIREWORK_ROCKET)) {
            interact(Hand.OFF_HAND);
            return;
        }

        SearchInvResult hotbar = InventoryUtility.findItemInHotBar(Items.FIREWORK_ROCKET);
        if (hotbar.found()) {
            run(legitUse.getValue(),
                    () -> {
                        InventoryUtility.saveSlot();
                        hotbar.switchTo();
                    },
                    () -> interact(Hand.MAIN_HAND),
                    InventoryUtility::returnSlot);
            return;
        }

        SearchInvResult inventory = InventoryUtility.findItemInInventory(Items.FIREWORK_ROCKET);
        if (!inventory.found()) return;
        int slot = inventory.slot();
        int selected = mc.player.getInventory().selectedSlot;
        run(legitUse.getValue(),
                () -> click(slot, selected, SlotActionType.SWAP),
                () -> interact(Hand.MAIN_HAND),
                () -> {
                    click(slot, selected, SlotActionType.SWAP);
                    sendPacket(new CloseHandledScreenC2SPacket(mc.player.playerScreenHandler.syncId));
                });
    }

    /** spread = true ise her adim ayri tick'te calisir. */
    private void run(boolean spread, Runnable... steps) {
        for (Runnable step : steps) {
            if (spread) queue.add(step);
            else step.run();
        }
    }

    private void click(int slot, int button, SlotActionType type) {
        mc.interactionManager.clickSlot(mc.player.playerScreenHandler.syncId, slot, button, type, mc.player);
    }

    private void interact(Hand hand) {
        mc.interactionManager.interactItem(mc.player, hand);
        mc.player.swingHand(hand);
    }

    public enum TakeoffMode {
        Legit,
        Rage
    }
}
