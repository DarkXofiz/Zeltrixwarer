package thunder.hack.features.modules.movement;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import thunder.hack.core.manager.client.ModuleManager;
import thunder.hack.features.modules.Module;
import thunder.hack.features.modules.combat.Aura;
import thunder.hack.setting.Setting;

/** CroxyWare ElytraBooster (Normal ve Custom modlari), 1.21 (Yarn) uyarlamasi. */
public class ElytraBooster extends Module {
    private static final String[] RANGES = {"0-5", "5-10", "10-15", "15-20", "20-25", "25-30", "30-35", "35-40", "40-45"};

    private final Setting<BoostMode> mode = new Setting<>("Mode", BoostMode.Normal);
    private final Setting<Float> speedX = new Setting<>("speedX", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Normal);
    private final Setting<Float> speedY = new Setting<>("speedY", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Normal);
    private final Setting<Boolean> adaptation = new Setting<>("Speed adaptation", false);
    private final Setting<Float> distance = new Setting<>("Distance from vector", 6.0F, 1.0F, 8.0F, v -> adaptation.getValue());
    private final Setting<Float> slowdown = new Setting<>("Slowdown strength", 1.0F, 0.1F, 1.0F, v -> adaptation.getValue());
    private final Setting<Float> yaw0 = new Setting<>("yaw 0-5", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw1 = new Setting<>("yaw 5-10", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw2 = new Setting<>("yaw 10-15", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw3 = new Setting<>("yaw 15-20", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw4 = new Setting<>("yaw 20-25", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw5 = new Setting<>("yaw 25-30", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw6 = new Setting<>("yaw 30-35", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw7 = new Setting<>("yaw 35-40", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> yaw8 = new Setting<>("yaw 40-45", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch0 = new Setting<>("pitch 0-5", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch1 = new Setting<>("pitch 5-10", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch2 = new Setting<>("pitch 10-15", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch3 = new Setting<>("pitch 15-20", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch4 = new Setting<>("pitch 20-25", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch5 = new Setting<>("pitch 25-30", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch6 = new Setting<>("pitch 30-35", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch7 = new Setting<>("pitch 35-40", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);
    private final Setting<Float> pitch8 = new Setting<>("pitch 40-45", 1.5F, 1.5F, 2.5F, v -> mode.getValue() == BoostMode.Custom);

    private Vec3d captured;

    public ElytraBooster() {
        super("ElytraBooster", Module.Category.MOVEMENT);
    }

    public static ElytraBooster getInstance() {
        return ModuleManager.elytraBooster;
    }

    @Override
    public void onDisable() {
        super.onDisable();
        captured = null;
    }

    public void captureVelocity(ClientPlayerEntity player) {
        captured = isEnabled() && player.isFallFlying() ? player.getVelocity() : null;
    }

    public void amplifyBoost(ClientPlayerEntity player) {
        if (captured == null) return;
        Vec3d before = captured;
        captured = null;
        // fisek bu tick hiz eklemediyse dokunma
        if (player.getVelocity().equals(before)) return;

        float x, y;
        if (mode.getValue() == BoostMode.Custom) {
            float yaw = fold(MathHelper.wrapDegrees(player.getYaw()));
            float pitch = fold(MathHelper.wrapDegrees(player.getPitch()));
            y = pick(index(pitch), pitch0, pitch1, pitch2, pitch3, pitch4, pitch5, pitch6, pitch7, pitch8);
            x = Math.max(pick(index(yaw), yaw0, yaw1, yaw2, yaw3, yaw4, yaw5, yaw6, yaw7, yaw8), y);
        } else {
            x = speedX.getValue();
            y = speedY.getValue();
        }

        float scale = targetScale(player);
        x *= scale;
        y *= scale;

        Vec3d look = player.getRotationVector();
        player.setVelocity(before.add(
                look.x * 0.1 + (look.x * x - before.x) * 0.5,
                look.y * 0.1 + (look.y * y - before.y) * 0.5,
                look.z * 0.1 + (look.z * x - before.z) * 0.5));
    }

    private float targetScale(ClientPlayerEntity player) {
        if (!adaptation.getValue() || !ModuleManager.aura.isEnabled() || Aura.target == null) return 1.0F;
        double dist = player.getEyePos().distanceTo(Aura.target.getBoundingBox().getCenter());
        double range = distance.getValue();
        if (dist >= range) return 1.0F;
        return (float) (1.0 - slowdown.getValue() * (1.0 - dist / range));
    }

    @SafeVarargs
    private static float pick(int i, Setting<Float>... settings) {
        return settings[i].getValue();
    }

    private static float fold(float angle) {
        float a = Math.abs(angle);
        if (a > 90.0F) a = 180.0F - a;
        if (a > 45.0F) a = 90.0F - a;
        return a;
    }

    private static int index(float angle) {
        return Math.min((int) (angle / 5.0F), 8);
    }

    public enum BoostMode {
        Normal,
        Custom
    }
}
