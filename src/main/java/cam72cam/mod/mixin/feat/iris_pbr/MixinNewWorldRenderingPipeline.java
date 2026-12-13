package cam72cam.mod.mixin.feat.iris_pbr;

import cam72cam.mod.render.opengl.PBRTextures;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.irisshaders.iris.mixinterface.GpuTextureInterface;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;


/**
 * PBR handler for RenderContext (optional)
 */
@Pseudo
@Mixin(value = IrisRenderingPipeline.class, remap = false)
public class MixinNewWorldRenderingPipeline {
    @Shadow
    private int currentNormalTexture;

    @Shadow
    private int currentSpecularTexture;

    @Inject(method = "onSetShaderTexture", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/pbr/texture/PBRTextureManager;notifyPBRTexturesChanged()V"))
    public void onSetPBRTex(GpuTextureView id, CallbackInfo ci) {
        PBRTextures textures = PBRTextures.forAlbedo(id);
        if (textures != null) {
            GpuTextureView norm = textures.normals();
            if (norm != null && !norm.isClosed()) {
                currentNormalTexture = ((GpuTextureInterface) norm.texture()).iris$getGlId();
            }
            GpuTextureView spec = textures.specular();
            if (spec != null && !spec.isClosed()) {
                currentSpecularTexture = ((GpuTextureInterface) spec.texture()).iris$getGlId();
            }
        }
    }

}
