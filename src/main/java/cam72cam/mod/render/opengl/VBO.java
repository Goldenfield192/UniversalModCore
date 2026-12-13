package cam72cam.mod.render.opengl;

import cam72cam.mod.event.ClientEvents;
import cam72cam.mod.model.obj.VertexBuffer;
import cam72cam.mod.render.ShaderHelper;
import cam72cam.mod.util.With;
import com.google.common.collect.Range;
import com.google.common.collect.TreeRangeMap;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.util.ARGB;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

public class VBO {
    private static final Set<VBO> vbos = new HashSet<>();
    private static final ExecutorService pool = new ThreadPoolExecutor(0, Runtime.getRuntime().availableProcessors(),
            5L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), runnable -> {
                Thread thread = new Thread(runnable, "UMC-VertexBufferLoader");
                thread.setPriority(Thread.MIN_PRIORITY);
                return thread;
            });

    public static void registerClientEvents() {
        ClientEvents.TICK.subscribe(() -> {
            long cutoff = System.currentTimeMillis() - 30_000;
            vbos.removeIf(vbo -> {
                if (vbo.lastUsed >= cutoff) {
                    return false;
                }
                vbo.releaseGeometry();
                return true;
            });
        });
    }

    private final Supplier<VertexBuffer> buffer;
    private final Consumer<RenderState> settings;
    private Future<VertexBuffer> loader;
    private Geometry geometry;
    private long lastUsed;

    public VBO(Supplier<VertexBuffer> buffer, Consumer<RenderState> settings) {
        this.buffer = buffer;
        this.settings = settings;
    }

    private Geometry load(boolean wait) {
        RenderSystem.assertOnRenderThread();
        lastUsed = System.currentTimeMillis();
        vbos.add(this);
        if (geometry == null) {
            if (loader == null) {
                loader = pool.submit(buffer::get);
            }
            if (wait || loader.isDone()) {
                try {
                    geometry = new Geometry(Objects.requireNonNull(loader.get(), "Missing VBO data"));
                    loader = null;
                } catch (ExecutionException e) {
                    loader = null;
                    throw new IllegalStateException("Cannot load VBO", e.getCause());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while loading VBO", e);
                }
            }
        }
        return geometry;
    }

    // Iris' BufferBuilder fills these IDs, tangents and mid-UVs at vertex emission time.
    // Keep references to its optional classes inside a holder that only runs when Iris is loaded.
    private record IrisIds(int entity, int blockEntity, int item) {
        private static IrisIds capture() {
            if (!net.irisshaders.iris.vertices.ImmediateState.isRenderingLevel
                    || net.irisshaders.iris.vertices.ImmediateState.skipExtension.get()
                    || !net.irisshaders.iris.Iris.isPackInUseQuick()) {
                return null;
            }
            var captured = net.irisshaders.iris.uniforms.CapturedRenderingState.INSTANCE;
            return new IrisIds(captured.getCurrentRenderedEntity(), captured.getCurrentRenderedBlockEntity(),
                    captured.getCurrentRenderedItem());
        }

        private int offset(VertexFormat format) {
            return format.getOffset(net.irisshaders.iris.vertices.IrisVertexFormats.ENTITY_ID_ELEMENT);
        }

        private void write(ByteBuffer data, int offset) {
            data.putShort(offset, (short) entity);
            data.putShort(offset + 2, (short) blockEntity);
            data.putShort(offset + 4, (short) item);
        }
    }

    private record Attributes(int light, IrisIds iris) {}

    private static class Geometry {
        private final int vertexCount;
        private VertexBuffer source;
        private final Upload vanilla = new Upload();
        private final Upload extended = new Upload();

        private Geometry(VertexBuffer source) {
            this.vertexCount = source.data.length / source.stride;
            this.source = source;
        }

        private void draw(RenderState state, int first, int count) {
            Objects.checkFromIndexSize(first, count, vertexCount);
            IrisIds ids = ShaderHelper.isIrisInstalled() ? IrisIds.capture() : null;
            Upload upload = ids == null ? vanilla : extended;
            Attributes attributes = new Attributes(RenderContext.packedLight(state), ids);
            if (upload.vertices == null) {
                upload.bake(source, vertexCount, attributes);
                if (vanilla.vertices != null && (!ShaderHelper.isIrisInstalled() || extended.vertices != null)) {
                    source = null;
                }
            }
            upload.draw(state, first, count, attributes);
        }
    }

    private static class Upload {
        private GpuBuffer vertices;
        private ByteBufferBuilder bytes;
        private MeshData mesh;
        private VertexFormat format;
        private final TreeRangeMap<Integer, Attributes> attributes = TreeRangeMap.create();

        private void bake(VertexBuffer source, int vertexCount, Attributes initial) {
            // Iris extends this builder on the render thread and computes each triangle's tangent/mid-UV.
            bytes = new ByteBufferBuilder(Math.multiplyExact(vertexCount, DefaultVertexFormat.NEW_ENTITY.getVertexSize()));
            try {
                BufferBuilder builder = new BufferBuilder(bytes, VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.NEW_ENTITY);
                emit(source, builder, initial.light());
                mesh = builder.buildOrThrow();
                format = mesh.drawState().format();
                vertices = RenderSystem.getDevice().createBuffer(() -> "UMC model vertices",
                        GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, mesh.vertexBuffer());
                attributes.put(Range.closedOpen(0, vertexCount), initial);
            } catch (RuntimeException | Error failure) {
                close();
                throw failure;
            }
        }

        private void draw(RenderState state, int first, int count, Attributes required) {
            Range<Integer> range = Range.closedOpen(first, first + count);
            Map.Entry<Range<Integer>, Attributes> existing = attributes.getEntry(first);
            if (existing == null || !existing.getKey().encloses(range) || !existing.getValue().equals(required)) {
                int stride = format.getVertexSize();
                ByteBuffer data = mesh.vertexBuffer();
                int lightOffset = format.getOffset(VertexFormatElement.UV2);
                int idOffset = required.iris() != null ? required.iris().offset(format) : -1;
                int startByte = first * stride;
                int endByte = (first + count) * stride;
                for (int vertex = startByte; vertex < endByte; vertex += stride) {
                    data.putShort(vertex + lightOffset, (short) required.light());
                    data.putShort(vertex + lightOffset + 2, (short) (required.light() >>> 16));
                    if (idOffset >= 0) {
                        required.iris().write(data, vertex + idOffset);
                    }
                }
                RenderSystem.getDevice().createCommandEncoder().writeToBuffer(
                        vertices.slice(startByte, endByte - startByte), data.slice(startByte, endByte - startByte));
                attributes.putCoalescing(range, required);
            }
            RenderContext.drawVbo(state, vertices, format, first, count);
        }

        private void close() {
            if (vertices != null) {
                vertices.close();
                vertices = null;
            }
            if (mesh != null) {
                mesh.close();
                mesh = null;
            }
            if (bytes != null) {
                bytes.close();
                bytes = null;
            }
            attributes.clear();
        }
    }

    private static void emit(VertexBuffer source, BufferBuilder builder, int light) {
        float[] data = source.data;
        for (int i = 0; i < data.length; i += source.stride) {
            int color = i + source.colorOffset;
            int uv = i + source.textureOffset;
            int normal = i + source.normalOffset;
            builder.addVertex(data[i], data[i + 1], data[i + 2],
                    ARGB.colorFromFloat(data[color + 3], data[color], data[color + 1], data[color + 2]),
                    data[uv], data[uv + 1], OverlayTexture.NO_OVERLAY, light,
                    source.hasNormals ? data[normal] : 0, source.hasNormals ? data[normal + 1] : 1,
                    source.hasNormals ? data[normal + 2] : 0);
        }
    }

    public Binding bind(RenderState state) {
        return bind(state, false);
    }

    public Binding bind(RenderState state, boolean waitForLoad) {
        return new Binding(state, waitForLoad);
    }

    public class Binding implements With {
        private final Geometry boundGeometry;
        private RenderState state;

        protected Binding(RenderState state, boolean wait) {
            boundGeometry = load(wait || state.getStage().insideGui());
            if (boundGeometry != null) {
                this.state = state.clone();
                settings.accept(this.state);
                if (this.state.getStage() == RenderContext.Stage.GUI) {
                    this.state.lightmap(0.9f, 0.9f).color(1, 1, 1, 1);
                }
            }
        }

        public boolean isLoaded() {
            return state != null && geometry == boundGeometry;
        }

        @Override
        public void restore() {
            state = null;
        }

        protected With push(Consumer<RenderState> mod) {
            if (!isLoaded()) {
                return () -> {};
            }
            RenderState previous = state;
            RenderState nested = previous.clone();
            mod.accept(nested);
            state = nested;
            return () -> state = previous;
        }

        /** Draw a contiguous range in the original triangle vertex order. */
        protected void drawRange(int first, int count) {
            if (!isLoaded() || count == 0) {
                return;
            }
            boundGeometry.draw(state, first, count);
        }

        public void draw() {
            if (isLoaded()) {
                drawRange(0, boundGeometry.vertexCount);
            }
        }
    }

    private void releaseGeometry() {
        if (loader != null) {
            loader.cancel(false);
            loader = null;
        }
        if (geometry != null) {
            geometry.vanilla.close();
            geometry.extended.close();
            geometry = null;
        }
    }

    /** Release the CPU copy and the persistent GPU buffers. A later binding can reload the model. */
    public void free() {
        Minecraft.getInstance().execute(() -> {
            vbos.remove(this);
            releaseGeometry();
        });
    }
}
