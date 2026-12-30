package cam72cam.mod.entity.boundingbox;

import cam72cam.mod.math.Vec3d;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.RayTraceResult;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

/** Default implementation of IBoundingBox */
@ApiStatus.Internal
public class DefaultBoundingBox implements IBoundingBox {
    public final AxisAlignedBB internal;
    private Vec3d minCached;
    private Vec3d centerCached;
    private Vec3d maxCached;

    public DefaultBoundingBox(AxisAlignedBB internal) {
        this.internal = internal;
    }

    @Override
    public Vec3d min() {
        if (minCached == null) {
            minCached = new Vec3d(internal.minX, internal.minY, internal.minZ);
        }
        return minCached;
    }

    @Override
    public Vec3d center() {
        if (centerCached == null) {
            centerCached = new Vec3d(internal.getCenter());
        }
        return centerCached;
    }

    @Override
    public Vec3d max() {
        if (maxCached == null) {
            maxCached = new Vec3d(internal.maxX, internal.maxY, internal.maxZ);
        }
        return maxCached;
    }

    @Override
    public IBoundingBox expand(Vec3d centered) {
        return IBoundingBox.from(internal.expand(centered.x, centered.y, centered.z));
    }

    @Override
    public IBoundingBox contract(Vec3d centered) {
        return IBoundingBox.from(internal.contract(centered.x, centered.y, centered.z));
    }

    @Override
    public IBoundingBox grow(Vec3d val) {
        return IBoundingBox.from(internal.grow(val.x, val.y, val.z));
    }

    @Override
    public IBoundingBox offset(Vec3d vec3d) {
        return IBoundingBox.from(internal.offset(vec3d.internal()));
    }

    @Override
    public CollisionResult adjustMovement(IBoundingBox other, Vec3d velocity) {
        AxisAlignedBB current = BoundingBox.from(other);
        double x = velocity.x;
        double y = velocity.y;
        double z = velocity.z;
        boolean collidedY = false;

        if (y != 0.0D) {
            double clampedY = internal.calculateYOffset(current, y);
            collidedY = clampedY != y;
            y = clampedY;
            current = current.offset(0.0D, y, 0.0D);
        }
        if (x != 0.0D) {
            x = internal.calculateXOffset(current, x);
            current = current.offset(x, 0.0D, 0.0D);
        }
        if (z != 0.0D) {
            z = internal.calculateZOffset(current, z);
        }

        return new CollisionResult(new Vec3d(x, y, z), collidedY && velocity.y < 0.0D);
    }

    @Override
    public boolean intersects(Vec3d min, Vec3d max) {
        return internal.intersects(min.x, min.y, min.z, max.x, max.y, max.z);
    }

    @Override
    public IBoundingBox expandToFit(IBoundingBox other) {
        Vec3d min = min();
        Vec3d max = max();

        min = min.min(other.min());
        max = max.max(other.max());

        return IBoundingBox.from(min, max);
    }

    @Override
    public Optional<Vec3d> intersectsSegment(Vec3d startVec, Vec3d endVec) {
        RayTraceResult result = internal.calculateIntercept(startVec.internal(), endVec.internal());
        return result == null ? Optional.empty() : Optional.of(new Vec3d(result.hitVec));
    }

    @Override
    public boolean contains(Vec3d vec) {
        return internal.contains(vec.internal());
    }
}
