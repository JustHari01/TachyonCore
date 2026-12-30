package dev.tachyoncore.mc;

import java.util.function.BooleanSupplier;

/**
 * Loader-neutral visibility bound hook (lives outside {@code .mixin} per {@code BL-07}).
 *
 * <p>In Vanilla and Fabric, {@code LivingEntity.getVisibilityPercent(Entity)} starts at {@code 1.0}
 * and only multiplies by factors in {@code (0, 1]} ({@code 0.8}, {@code 0.7 * max(0.1, armor)},
 * {@code 0.5}), so it is strictly {@code <= 1.0}. On NeoForge/Forge, {@code LivingVisibilityEvent}
 * could raise visibility above {@code 1.0} if a mod registers a listener; loader entrypoints
 * register a live bus listener check so distance-first targeting pruning stays 100% sound.
 */
public final class TachyonTargetingHelper {
    private static volatile BooleanSupplier visibilityBoundedCheck = () -> true;

    private TachyonTargetingHelper() {}

    public static void registerVisibilityBoundedCheck(BooleanSupplier check) {
        if (check != null) {
            visibilityBoundedCheck = check;
        }
    }

    public static boolean isVisibilityBoundedToOne() {
        return visibilityBoundedCheck.getAsBoolean();
    }
}
