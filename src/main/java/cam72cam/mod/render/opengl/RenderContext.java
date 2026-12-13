package cam72cam.mod.render.opengl;

import cam72cam.mod.ModCore;
import cam72cam.mod.util.With;
import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.DepthTestFunction;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.fml.ModList;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL32;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class RenderContext {
    public static final int FULL_BRIGHT = 240;
    public static final MultiBufferSource.BufferSource IMMEDIATE = MultiBufferSource.immediate(new ByteBufferBuilder(16 * 1024));
    public static final Supplier<String> UMC_DEBUG = () -> "UMC";

    // Iris' NeoForge pipeline builder inherits the entity/shadow shader classification from the parent.
    private static final ResourceLocation SHADER = ResourceLocation.fromNamespaceAndPath(ModCore.MODID, "umc_core");
    public static final RenderPipeline UMC_CORE = entityPipeline(RenderPipelines.ENTITY_CUTOUT, "entity");
    private static final RenderPipeline UMC_TRANSLUCENT = entityPipeline(RenderPipelines.ENTITY_TRANSLUCENT, "entity_translucent");
    public static final RenderType UMC_CORE_RT = RenderType.create("umc_core", 4194304, UMC_CORE,
            RenderType.CompositeState.builder().createCompositeState(false));
    private static final Map<PipelineKey, RenderPipeline> PIPELINES = new HashMap<>();

    public static float lastLightX;
    public static float lastLightY;
    public static final ThreadLocal<RenderState> currentState = new ThreadLocal<>();
    private static Vector4f colorModulator = new Vector4f(1);
    private static int light = LightTexture.FULL_BRIGHT;
    private static final List<Runnable> deferredCall = new ArrayList<>();

    private RenderContext() {
    }

    private static RenderPipeline entityPipeline(RenderPipeline base, String name) {
        return base.toBuilder()
                .withLocation(ResourceLocation.fromNamespaceAndPath(ModCore.MODID, name))
                .withVertexShader(SHADER)
                .withFragmentShader(SHADER)
                .withVertexFormat(DefaultVertexFormat.NEW_ENTITY, VertexFormat.Mode.TRIANGLES)
                .build();
    }

    public static With apply(RenderState state) {
        List<Runnable> restore = new ArrayList<>();

        if (state.model_view != null) {
            Matrix4f previous = new Matrix4f(RenderSystem.getModelViewMatrix());
            restore.add(() -> RenderSystem.getModelViewMatrix().set(previous));
            RenderSystem.getModelViewMatrix().set(state.model_view.convertToMoj().transpose());
        }

        if (state.projection != null) {
            // Vanilla's backupProjectionMatrix has one slot. A nested sprite bake needs its own slice.
            GpuBufferSlice previous = RenderSystem.getProjectionMatrixBuffer();
            ProjectionType type = RenderSystem.getProjectionType();
            PerspectiveProjectionMatrixBuffer projection = new PerspectiveProjectionMatrixBuffer("UMC");
            restore.add(projection::close);
            restore.add(() -> RenderSystem.setProjectionMatrix(previous, type));
            RenderSystem.setProjectionMatrix(projection.getBuffer(state.projection.convertToMoj().transpose()), type);
        }

        if (state.texture != null && state.texture != Texture.NO_TEXTURE) {
            GpuTextureView previous = RenderSystem.getShaderTexture(0);
            RenderState previousState = currentState.get();
            GpuTextureView texture = state.texture.getTexView();
            restore.add(() -> RenderSystem.setShaderTexture(0, previous));
            With pbr = PBRTextures.bind(texture, state);
            restore.add(pbr::close);
            restore.add(() -> {
                if (previousState == null) currentState.remove();
                else currentState.set(previousState);
            });
            currentState.set(state);
            RenderSystem.setShaderTexture(0, texture);
        }

        if (state.color != null) {
            Vector4f previous = colorModulator;
            restore.add(() -> colorModulator = previous);
            colorModulator = new Vector4f(state.color);
        }

        if (state.lightmap != null) {
            int previous = light;
            restore.add(() -> light = previous);
            light = packedLight(state);
        }
        if (state.scissor_test != null) {
            ScissorState old = RenderSystem.getScissorStateForRenderTypeDraws();
            if (old.enabled()) {
                int x = old.x(), y = old.y(), w = old.width(), h = old.height();
                restore.add(() -> RenderSystem.enableScissorForRenderTypeDraws(x, y, w, h));
            } else {
                restore.add(RenderSystem::disableScissorForRenderTypeDraws);
            }
            if (!state.scissor_test) {
                RenderSystem.disableScissorForRenderTypeDraws();
            } else if (state.scissor_range != null) {
                Window window = Minecraft.getInstance().getWindow();
                int scale = window.getGuiScale();

                int x = (int) (state.scissor_range.getMinX() * scale);
                int y = (int) (state.scissor_range.getMaxY() * scale);
                int width = (int) (state.scissor_range.getWidth() * scale);
                int height = (int) (state.scissor_range.getHeight() * scale);

                //We set origin point at Top-Left corner but OpenGL takes Bottom-Left corner, so wraps y
                RenderSystem.enableScissorForRenderTypeDraws(x, window.getHeight() - y, width, height);
            }
        }

        if (state.stage == Stage.ITEM_SPRITE_TEX) {
            GpuBufferSlice previous = RenderSystem.getShaderLights();
            restore.add(() -> RenderSystem.setShaderLights(previous));
            Minecraft.getInstance().gameRenderer.getLighting().setupFor(Lighting.Entry.ITEMS_3D);
        }

        return () -> restore.reversed().forEach(Runnable::run);
    }

    static int packedLight(RenderState state) {
        if (state.lightmap == null) return light;
        int block = (int) (Math.clamp(state.lightmap[0], 0, 1) * FULL_BRIGHT);
        int sky = (int) (Math.clamp(state.lightmap[1], 0, 1) * FULL_BRIGHT);
        return block | sky << 16;
    }

    static void drawVbo(RenderState state, GpuBuffer vertices, VertexFormat format, int firstVertex, int vertexCount) {
        boolean translucent = state.blend != null && state.blend.enabled;
        RenderPipeline base = switch (state.stage) {
            case GUI -> RenderPipelines.GUI_TEXTURED;
            case ITEM_IN_WORLD, ITEM_IN_GUI, ITEM_SPRITE_TEX ->
                    translucent ? RenderPipelines.ENTITY_TRANSLUCENT : RenderPipelines.ENTITY_CUTOUT;
            default -> translucent ? UMC_TRANSLUCENT : UMC_CORE;
        };
        RenderPipeline pipeline = pipeline(base, state, format, VertexFormat.Mode.TRIANGLES);
        try (With ignored = apply(state)) {
            drawPass(pipeline, state, vertices, pass -> pass.draw(firstVertex, vertexCount));
        }
    }

    static void drawMesh(MeshData mesh, RenderState state, RenderPipeline base) {
        try (mesh; With ignored = apply(state)) {
            MeshData.DrawState draw = mesh.drawState();
            RenderPipeline pipeline = pipeline(base, state, draw.format(), draw.mode());
            GpuBuffer vertices = draw.format().uploadImmediateVertexBuffer(mesh.vertexBuffer());
            GpuBuffer indices;
            VertexFormat.IndexType type;
            if (mesh.indexBuffer() == null) {
                RenderSystem.AutoStorageIndexBuffer sequential = RenderSystem.getSequentialBuffer(draw.mode());
                indices = sequential.getBuffer(draw.indexCount());
                type = sequential.type();
            } else {
                indices = draw.format().uploadImmediateIndexBuffer(mesh.indexBuffer());
                type = draw.indexType();
            }
            drawPass(pipeline, state, vertices, pass -> {
                pass.setIndexBuffer(indices, type);
                pass.drawIndexed(0, 0, draw.indexCount(), 1);
            });
        }
    }

    private static void drawPass(RenderPipeline pipeline, RenderState state, GpuBuffer vertices, Consumer<RenderPass> draw) {
        Minecraft mc = Minecraft.getInstance();
        GpuBufferSlice transforms = RenderSystem.getDynamicUniforms().writeTransform(
                RenderSystem.getModelViewMatrix(), colorModulator, RenderSystem.getModelOffset(),
                RenderSystem.getTextureMatrix(), RenderSystem.getShaderLineWidth());
        RenderTarget target = mc.getMainRenderTarget();
        GpuTextureView color = RenderSystem.outputColorTextureOverride != null
                ? RenderSystem.outputColorTextureOverride : target.getColorTextureView();
        GpuTextureView depth = RenderSystem.outputDepthTextureOverride != null
                ? RenderSystem.outputDepthTextureOverride : target.getDepthTextureView();

        // Resolve textures before opening the pass. Texture loading can itself submit encoder commands.
        GpuTextureView previousAlbedo = RenderSystem.getShaderTexture(0);
        GpuTextureView albedo = previousAlbedo;
        if (albedo == null && pipeline.getSamplers().contains("Sampler0")) {
            albedo = Texture.getTexView(TextureAtlas.LOCATION_BLOCKS);
        }
        GpuTextureView overlay = RenderSystem.getShaderTexture(1);
        if (overlay == null && pipeline.getSamplers().contains("Sampler1")) {
            try {
                mc.gameRenderer.overlayTexture().setupOverlayColor();
                overlay = RenderSystem.getShaderTexture(1);
            } finally {
                mc.gameRenderer.overlayTexture().teardownOverlayColor();
            }
        }

        try (With blend = state.blend != null ? state.blend.applyConstantColor() : () -> {};
             RenderPass pass = RenderSystem.getDevice().createCommandEncoder()
                                           .createRenderPass(UMC_DEBUG, color, OptionalInt.empty(), depth, OptionalDouble.empty())) {
            pass.setPipeline(pipeline);
            ScissorState scissor = RenderSystem.getScissorStateForRenderTypeDraws();
            if (scissor.enabled()) pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("DynamicTransforms", transforms);
            pass.setVertexBuffer(0, vertices);
            if (pipeline.getSamplers().contains("Sampler0")) pass.bindSampler("Sampler0", albedo);
            if (pipeline.getSamplers().contains("Sampler1")) pass.bindSampler("Sampler1", overlay);
            if (pipeline.getSamplers().contains("Sampler2")) pass.bindSampler("Sampler2", mc.gameRenderer.lightTexture().getTextureView());
            draw.accept(pass);
        }

        // Iris mirrors the pass' Sampler0 into RenderSystem during draw, including our atlas fallback.
        if (RenderSystem.getShaderTexture(0) != previousAlbedo) {
            RenderSystem.setShaderTexture(0, previousAlbedo);
        }
    }

    private record PipelineKey(RenderPipeline base, VertexFormat format, VertexFormat.Mode mode,
                               DepthTestFunction depth, boolean cull, boolean depthWrite, BlendFunction blend) {}

    private static RenderPipeline pipeline(RenderPipeline base, RenderState state, VertexFormat format, VertexFormat.Mode mode) {
        DepthTestFunction depth = state.depth_test == null ? base.getDepthTestFunction() :
                state.depth_test ? DepthTestFunction.LEQUAL_DEPTH_TEST : DepthTestFunction.NO_DEPTH_TEST;
        boolean cull = state.cull_face != null ? state.cull_face : base.isCull();
        boolean write = state.depth_mask != null ? state.depth_mask : base.isWriteDepth();
        BlendFunction blend = state.blend != null ? state.blend.function : base.getBlendFunction().orElse(null);
        if (base.getVertexFormat() == format && base.getVertexFormatMode() == mode && base.getDepthTestFunction() == depth
                && base.isCull() == cull && base.isWriteDepth() == write && Objects.equals(base.getBlendFunction().orElse(null), blend)) {
            return base;
        }
        PipelineKey key = new PipelineKey(base, format, mode, depth, cull, write, blend);
        return PIPELINES.computeIfAbsent(key, k -> {
            RenderPipeline.Builder builder = k.base.toBuilder()
                    .withLocation(ResourceLocation.fromNamespaceAndPath(ModCore.MODID, "variant/" + PIPELINES.size()))
                    .withVertexFormat(k.format, k.mode)
                    .withDepthTestFunction(k.depth).withCull(k.cull).withDepthWrite(k.depthWrite);
            return (k.blend == null ? builder.withoutBlend() : builder.withBlend(k.blend)).build();
        });
    }

    public static void checkError() {
        int err = GL32.glGetError();
        if (err != 0) ModCore.error("OpenGL error: %s", err);
    }

    public static void addDeferred(Runnable runnable) {
        deferredCall.add(runnable);
    }

    public static boolean hasDeferred() {
        return !deferredCall.isEmpty();
    }

    public static void flushDeferred() {
        deferredCall.forEach(Runnable::run);
        deferredCall.clear();
    }

    public enum Stage {
        BLOCK,

        ENTITY, //Also particles

        ITEM_SPRITE_TEX,
        ITEM_IN_WORLD,
        ITEM_IN_GUI,

        GUI,

        OVERLAY,      //Mouseover...
        OVERLAY_TEXT, //Name plates...

        NONE;

        public boolean insideGui() {
            return this == ITEM_IN_GUI || this == ITEM_SPRITE_TEX;
        }
    }
}
