package cam72cam.mod.entity.boundingbox;

import cam72cam.mod.math.Vec3d;
import org.jetbrains.annotations.NotNull;

/**
 * Result object of adjusted bounding box collision
 */
public final class CollisionResult {
    /**
     * Adjusted movement
     */
    public final Vec3d motion;

    /**
     * True when the box provides an upward supporting so the target entity should not continuously apply gravity
     */
    public final boolean grounded;

    public CollisionResult(@NotNull Vec3d motion, boolean grounded) {
        this.motion = motion;
        this.grounded = grounded;
    }
}
