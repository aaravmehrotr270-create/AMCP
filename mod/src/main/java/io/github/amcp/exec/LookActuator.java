package io.github.amcp.exec;

import io.github.amcp.BodyLook;
import io.github.amcp.CharacterContext;
import io.github.amcp.Intent;
import io.github.amcp.IntentResult;
import io.github.amcp.PuppetDriver;
import io.github.amcp.vision.SceneRenderer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * Kind.LOOK: turn to look, then (only after the aim predicate is true) capture
 * a Tier-0 scene (vx1 §8.5). A capture before the turn is the one failure mode
 * that destroys trust, so the ordering is enforced here, not by callers.
 */
public final class LookActuator implements Actuator {
    private static final double AIM_TOLERANCE_DEG = 3.0;
    private static final double MAX_WALK_DISTANCE = 24.0;
    private static final int CAPTURE_TIMEOUT_TICKS = 100;

    private final CharacterContext owner;
    private Intent current;
    private Vec3 target;
    private String targetName;
    private Targeting targeting;
    private double range = 6.0;
    private boolean wantCapture;
    private boolean viewMode;
    private boolean aimed;
    private boolean captureStarted;
    private long captureRequestTick = -1;
    private int walkTicks;
    private int aimSettleTicks;
    private String failure = "";
    private double lastYawError = 180;

    private interface Targeting {
        Vec3 point();

        boolean valid();
    }

    public LookActuator(CharacterContext owner) {
        this.owner = owner;
    }

    @Override
    public Intent.Kind kind() {
        return Intent.Kind.LOOK;
    }

    @Override
    public void start(Intent intent) {
        current = intent;
        target = null;
        targeting = null;
        aimed = false;
        viewMode = false;
        captureStarted = false;
        captureRequestTick = -1;
        walkTicks = 0;
        aimSettleTicks = 0;
        failure = "";
        wantCapture = !"false".equalsIgnoreCase(String.valueOf(
                intent.args().getOrDefault("capture", "true")));
        range = switch (String.valueOf(intent.args().getOrDefault("closeness", "mid"))
                .toLowerCase(java.util.Locale.ROOT)) {
            case "close" -> 2.5;
            case "far" -> 16.0;
            default -> 6.0;
        };
        ServerPlayer body = owner.body();
        if (body == null) {
            failure = "NOT_READY";
            return;
        }
        targetName = stringArg(intent, "player");
        if ("true".equalsIgnoreCase(String.valueOf(intent.args().getOrDefault("view", "false")))) {
            useForwardView();
            return;
        }
        if (targetName != null) {
            ServerPlayer found = findPlayer(body, targetName);
            if (found == null) {
                failure = "NO_TARGET";
                return;
            }
            targeting = new Targeting() {
                @Override
                public Vec3 point() {
                    return found.getEyePosition();
                }

                @Override
                public boolean valid() {
                    return found.isAlive() && found.level() == body.level();
                }
            };
            target = found.getEyePosition();
            return;
        }
        int x = intArg(intent, "x", Integer.MIN_VALUE);
        int y = intArg(intent, "y", Integer.MIN_VALUE);
        int z = intArg(intent, "z", Integer.MIN_VALUE);
        if (x != Integer.MIN_VALUE && y != Integer.MIN_VALUE && z != Integer.MIN_VALUE) {
            Vec3 block = Vec3.atCenterOf(new net.minecraft.core.BlockPos(x, y, z));
            targeting = new Targeting() {
                @Override
                public Vec3 point() {
                    return block;
                }

                @Override
                public boolean valid() {
                    return true;
                }
            };
            target = block;
            return;
        }
        LivingEntity nearest = nearestEntity(body);
        if (nearest == null) {
            // No target named and nothing nearby: "look at the view" is a forward
            // capture, not a failure (vx1 §8.5 scenery request).
            useForwardView();
            return;
        }
        targeting = new Targeting() {
            @Override
            public Vec3 point() {
                return nearest.getEyePosition();
            }

            @Override
            public boolean valid() {
                return nearest.isAlive() && nearest.level() == body.level();
            }
        };
        target = nearest.getEyePosition();
    }

    /** Look at and capture whatever is straight ahead. */
    private void useForwardView() {
        ServerPlayer body = owner.body();
        Vec3 ahead = body.getEyePosition().add(body.getLookAngle().scale(16.0));
        viewMode = true;
        targeting = new Targeting() {
            @Override
            public Vec3 point() {
                return ahead;
            }

            @Override
            public boolean valid() {
                return true;
            }
        };
        target = ahead;
    }

    @Override
    public Status tick() {
        if (!failure.isBlank()) return Status.FINISHED;
        ServerPlayer body = owner.body();
        if (body == null) {
            failure = "NOT_READY";
            return Status.FINISHED;
        }
        if (targeting == null || !targeting.valid()) {
            failure = "NO_TARGET";
            return Status.FINISHED;
        }
        target = targeting.point();
        double distance = body.getEyePosition().distanceTo(target);
        if (!aimed && !viewMode && distance > range) {
            if (distance > MAX_WALK_DISTANCE) {
                failure = "UNREACHABLE";
                return Status.FINISHED;
            }
            PuppetDriver driver = owner.driver();
            if (driver == null) {
                failure = "NOT_READY";
                return Status.FINISHED;
            }
            // Baritone stops at GoalNear radius; keeping walkRadius strictly below
            // range prevents it idling just outside the 3D eye-distance threshold.
            int walkRadius = Math.max(1, (int) Math.floor(range) - 1);
            if (walkTicks % 40 == 0) {
                driver.goTo((int) Math.floor(target.x), (int) Math.floor(target.y),
                        (int) Math.floor(target.z), walkRadius);
            }
            walkTicks++;
            if (walkTicks > 60 && !driver.isPathing() && distance <= 4.5) {
                // Close enough to see cleanly when the nearest standable cell sits
                // just beyond range (e.g. a chest tucked against a wall).
                range = distance + 0.25;
            } else if (walkTicks > 120) {
                failure = "UNREACHABLE";
                return Status.FINISHED;
            } else {
                return Status.RUNNING;
            }
        }
        if (!aimed) {
            if (walkTicks > 0) {
                PuppetDriver driver = owner.driver();
                if (driver != null && driver.isPathing()) {
                    driver.hardStop();
                }
            }
            double dx = target.x - body.getEyePosition().x;
            double dz = target.z - body.getEyePosition().z;
            double horizontal = Math.sqrt(dx * dx + dz * dz);
            double dy = target.y - body.getEyePosition().y;
            float wantedYaw = (float) (Math.toDegrees(Math.atan2(dz, dx)) - 90.0);
            float wantedPitch = (float) (-Math.toDegrees(Math.atan2(dy, Math.max(1.0e-4, horizontal))));
            BodyLook.smoothLookAngles(body, wantedYaw, wantedPitch);
            double yawError = Math.abs(wrap(wantedYaw - body.getYRot()));
            double pitchError = Math.abs(wrap(wantedPitch - body.getXRot()));
            lastYawError = yawError;
            if (yawError + pitchError < AIM_TOLERANCE_DEG) {
                aimed = true;
                io.github.amcp.AMCP.LOG.info("[AMCP] look aimed[{}] err={}°/{}° target={}",
                        owner.name(), String.format(java.util.Locale.ROOT, "%.2f", yawError),
                        String.format(java.util.Locale.ROOT, "%.2f", pitchError),
                        targetName == null ? target : targetName);
            } else {
                aimSettleTicks++;
                if (aimSettleTicks > 200) {
                    failure = "UNREACHABLE";
                    return Status.FINISHED;
                }
                return Status.RUNNING;
            }
        }
        if (!wantCapture) return Status.FINISHED;
        if (owner.vision() == null) {
            failure = "CAPTURE_FAILED";
            return Status.FINISHED;
        }
        if (!captureStarted) {
            // The aim predicate is true before the request exists: vx1 §8.5.
            captureRequestTick = owner.vision().requestCapture(owner.tick(),
                    body.getYRot(), body.getXRot(), "look");
            captureStarted = true;
            return Status.RUNNING;
        }
        if (owner.vision().latestTick() >= captureRequestTick) {
            // Wait briefly for a requested client Tier-1 frame before returning so Shape B
            // can attach the freshly captured PNG in the same turn (§8.6).
            if (owner.vision().isTier1Pending() && owner.tick() - captureRequestTick < 25) {
                return Status.RUNNING;
            }
            return Status.FINISHED;
        }
        if (owner.tick() - captureRequestTick > CAPTURE_TIMEOUT_TICKS) {
            failure = "CAPTURE_FAILED";
            return Status.FINISHED;
        }
        return Status.RUNNING;
    }

    @Override
    public void stop(String reason) {
        current = null;
        targeting = null;
        aimed = false;
        viewMode = false;
        captureStarted = false;
    }

    @Override
    public IntentResult evaluate(Intent intent) {
        if (!failure.isBlank()) return IntentResult.failed(intent, failure);
        if (!wantCapture) return IntentResult.succeeded(intent, "looked at target");
        if (owner.vision() == null || owner.vision().latest() == null) {
            return IntentResult.failed(intent, "CAPTURE_FAILED");
        }
        String scene = SceneRenderer.render(owner.vision().latest());
        return IntentResult.succeeded(intent, "aim_error="
                + String.format(java.util.Locale.ROOT, "%.2f", lastYawError)
                + "° capture=tier0 " + scene);
    }

    private static ServerPlayer findPlayer(ServerPlayer body, String name) {
        if (body.getServer() == null) return null;
        for (ServerPlayer player : body.getServer().getPlayerList().getPlayers()) {
            if (player == body) continue;
            if (player.getName().getString().equalsIgnoreCase(name)) return player;
        }
        return null;
    }

    private static LivingEntity nearestEntity(ServerPlayer body) {
        LivingEntity best = null;
        double bestDistance = 16.0 * 16.0;
        for (LivingEntity entity : body.level().getEntitiesOfClass(LivingEntity.class,
                body.getBoundingBox().inflate(16.0), e -> e != body && e.isAlive())) {
            double distance = entity.distanceToSqr(body);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = entity;
            }
        }
        return best;
    }

    private static double wrap(double degrees) {
        double value = degrees;
        while (value > 180) value -= 360;
        while (value < -180) value += 360;
        return value;
    }

    private static String stringArg(Intent intent, String key) {
        Object value = intent.args().get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int intArg(Intent intent, String key, int fallback) {
        Object value = intent.args().get(key);
        if (value instanceof Number number) return number.intValue();
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }
}
