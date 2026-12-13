package cam72cam.mod.render.opengl;

import cam72cam.mod.render.ShaderHelper;
import cam72cam.mod.util.With;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.irisshaders.iris.api.v0.IrisApi;
import net.neoforged.fml.ModList;

/** Material texture views resolved on the render thread before a draw starts its render pass. */
public record PBRTextures(GpuTextureView albedo, GpuTextureView normals, GpuTextureView specular) {
    private static PBRTextures current;

    static With bind(GpuTextureView albedo, RenderState state) {
        if (!ShaderHelper.isIrisShaderEnabled()) {
            return () -> {};
        }
        PBRTextures previous = current;
        current = new PBRTextures(albedo, view(state.getNormals()), view(state.getSpecular()));
        return () -> current = previous;
    }

    public static PBRTextures forAlbedo(GpuTextureView albedo) {
        return current != null && current.albedo == albedo ? current : null;
    }

    private static GpuTextureView view(Texture texture) {
        return texture == null || texture == Texture.NO_TEXTURE ? null : texture.getTexView();
    }
}
