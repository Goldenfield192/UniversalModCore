package cam72cam.mod.mixin.feat.vectorlized_collision;

import cam72cam.mod.entity.boundingbox.BoundingBox;
import cam72cam.mod.entity.boundingbox.CollisionResult;
import cam72cam.mod.entity.boundingbox.IBoundingBox;
import cam72cam.mod.math.Vec3d;
import com.llamalad7.mixinextras.expression.Definition;
import com.llamalad7.mixinextras.expression.Expression;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalBooleanRef;
import com.llamalad7.mixinextras.sugar.ref.LocalDoubleRef;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import net.minecraft.entity.Entity;
import net.minecraft.entity.MoverType;
import net.minecraft.util.math.AxisAlignedBB;
import org.spongepowered.asm.mixin.Debug;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Debug(export = true)
@Mixin(Entity.class)
public abstract class MixinEntity {
    @Shadow public boolean collided;
    @Shadow public boolean collidedVertically;
    @Shadow public boolean onGround;
    @Shadow public double motionZ;
    @Shadow public double motionY;
    @Shadow public double motionX;
    @Shadow public abstract AxisAlignedBB getEntityBoundingBox();

    @Inject(method = "move", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/world/World;getCollisionBoxes(Lnet/minecraft/entity/Entity;Lnet/minecraft/util/math/AxisAlignedBB;)Ljava/util/List;", ordinal = 3))
    public void checkUMCCollision(MoverType type, double x, double y, double z, CallbackInfo ci,
                                  @Local List<AxisAlignedBB> list,
                                  @Local(ordinal = 0) LocalDoubleRef x1, @Local(ordinal = 1) LocalDoubleRef y1, @Local(ordinal = 2) LocalDoubleRef z1,
                                  @Share("velocity") LocalRef<Vec3d> velocity, @Share("grounded") LocalBooleanRef grounded, @Share("handled") LocalBooleanRef handled) {
        IBoundingBox box = IBoundingBox.from(this.getEntityBoundingBox());
        Vec3d original = new Vec3d(x, y, z);
        Vec3d iter = original;
        boolean anyGrounded = false;
        boolean flag = false;

        for (AxisAlignedBB axisAlignedBB : new ArrayList<>(list)) {
            if (axisAlignedBB instanceof BoundingBox) {
                CollisionResult result = ((BoundingBox) axisAlignedBB).internal.adjustMovement(box, iter);
                iter = result.motion;
                anyGrounded |= result.grounded;
                flag = true;
                list.remove(axisAlignedBB);
            }
        }

        x1.set(iter.x);
        y1.set(iter.y);
        z1.set(iter.z);
        velocity.set(iter);
        grounded.set(anyGrounded);
        // If we have it handled by us
        handled.set(flag && (anyGrounded || !iter.equals(original)));
    }

    @Inject(method = "move", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/Entity;getEntityBoundingBox()Lnet/minecraft/util/math/AxisAlignedBB;", ordinal = 13))
    public void removeUMCBoxes(MoverType type, double x, double y, double z, CallbackInfo ci, @Local List<AxisAlignedBB> list) {
        list.removeIf(aabb -> aabb instanceof BoundingBox);
    }

    @Inject(method = "move", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/Entity;updateFallState(DZLnet/minecraft/block/state/IBlockState;Lnet/minecraft/util/math/BlockPos;)V", shift = At.Shift.BEFORE))
    public void applyGrounding(MoverType type, double x, double y, double z, CallbackInfo ci, @Share("grounded") LocalBooleanRef grounded) {
        if (grounded.get()) {
            this.onGround = true;
            this.collidedVertically = true;
            this.collided = true;
        }
    }

    @Inject(method = "move", at = @At(value = "INVOKE", target = "Lnet/minecraft/entity/Entity;canTriggerWalking()Z"))
    public void applyAdjustedVelocity(MoverType type, double x, double y, double z, CallbackInfo ci,
                                      @Local(ordinal = 0) double x1, @Local(ordinal = 1) double y1, @Local(ordinal = 2) double z1,
                                      @Share("velocity") LocalRef<Vec3d> velocity, @Share("handled") LocalBooleanRef handled) {
        if (!handled.get()) {
            return;
        }
        Vec3d result = velocity.get();
        if (Math.abs(x1 - result.x) > 1e-6 || Math.abs(y1 - result.y) > 1e-6 || Math.abs(z1 - result.z) > 1e-6) {
            return;
        }
        this.motionX = result.x;
        this.motionY = result.y;
        this.motionZ = result.z;
    }

    @Definition(id = "stepHeight", field = "Lnet/minecraft/entity/Entity;stepHeight:F")
    @Expression("this.stepHeight > 0.0")
    @ModifyExpressionValue(method = "move", at = @At(value = "MIXINEXTRAS:EXPRESSION"))
    public boolean skipStepUp(boolean original, @Share("handled") LocalBooleanRef handled) {
        // If we handled just bypass the stair logic here
        return !handled.get() && original;
    }
}
