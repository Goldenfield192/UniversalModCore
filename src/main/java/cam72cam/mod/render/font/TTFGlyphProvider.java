package cam72cam.mod.render.font;

import cam72cam.mod.ModCore;
import cam72cam.mod.resource.Identifier;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.awt.Color;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.font.LineMetrics;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;

final class TTFGlyphProvider implements GlyphProvider {
    // 28px glyphs fit inside our 32px design box, which UMCFontRenderer scales down to 16px.
    private static final int GLYPH_PX = 28;
    private static final float DESIGN_HEIGHT = 32.0F;
    private static final int PAGE_SIZE = 2048;
    private static final int MAX_PAGES = 2;
    // A pixel of transparent border keeps antialiasing from touching the neighboring glyph.
    private static final int GLYPH_PAD = 1;
    private static final int REPLACEMENT = '\uFFFD';
    private static final int MAX_MISSING_WARNINGS = 16;
    private static final FontRenderContext FRC = new FontRenderContext(null, true, false);

    private final Identifier fontId;
    private java.awt.Font font;
    private int ascent;
    private Glyph[][] glyphs = new Glyph[0x1100][];
    private final Page[] pages = new Page[MAX_PAGES];
    private int pageCount;
    private Glyph replacementGlyph;
    private boolean fullWarned;
    private final Set<Integer> missingWarned = new HashSet<>();

    TTFGlyphProvider(Identifier fontId) {
        this.fontId = fontId;
        this.font = readFont(fontId);
        updateAscent();
    }

    private static java.awt.Font readFont(Identifier id) {
        try (InputStream stream = id.getResourceStream()) {
            if (stream == null) {
                throw new IOException("missing resource");
            }
            return java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, stream)
                    .deriveFont(java.awt.Font.PLAIN, (float) GLYPH_PX);
        } catch (IOException | FontFormatException e) {
            throw new RuntimeException("Unable to load TTF font " + id, e);
        }
    }

    private void updateAscent() {
        LineMetrics metrics = font.getLineMetrics("Ag", FRC);
        ascent = (int) Math.ceil(metrics.getAscent());
    }

    @Override
    public float getFontHeightPx() {
        return DESIGN_HEIGHT;
    }

    @Override
    public float getAscent() {
        return ascent;
    }

    @Override
    public void reload() {
        java.awt.Font newFont;
        try {
            newFont = readFont(fontId);
        } catch (RuntimeException e) {
            ModCore.catching(e, "Failed to reload TTF font %s", fontId);
            return;
        }

        close();
        font = newFont;
        updateAscent();
    }

    @Override
    public void close() {
        for (int i = 0; i < pageCount; i++) {
            TextureUtil.deleteTexture(pages[i].textureId);
            pages[i] = null;
        }
        pageCount = 0;
        glyphs = new Glyph[0x1100][];
        replacementGlyph = null;
        fullWarned = false;
        missingWarned.clear();
    }

    @Override
    public void flush() {
        for (int i = 0; i < pageCount; i++) {
            if (pages[i].isDirty()) {
                pages[i].upload();
            }
        }
    }

    @Override
    public Glyph getGlyph(int cp) {
        int block = cp >>> 8;
        if (block >= glyphs.length) {
            return replacement(cp);
        }
        Glyph[] row = glyphs[block];
        if (row == null) {
            row = new Glyph[256];
            glyphs[block] = row;
        }
        Glyph glyph = row[cp & 255];
        if (glyph == null) {
            glyph = rasterize(cp);
            if (glyph == null) {
                glyph = replacement(cp);
            }
            row[cp & 255] = glyph;
        }
        return glyph;
    }

    private Glyph replacement(int cp) {
        if (replacementGlyph == null) {
            replacementGlyph = rasterize(REPLACEMENT);
            if (replacementGlyph == null) {
                replacementGlyph = rasterize('?');
            }
            if (replacementGlyph == null) {
                replacementGlyph = empty(0);
            }
        }
        if (missingWarned.add(cp) && missingWarned.size() <= MAX_MISSING_WARNINGS) {
            ModCore.warn("Font %s has no glyph for U+%04X", fontId, cp);
        }
        return replacementGlyph;
    }

    private static Glyph empty(float advance) {
        return new Glyph(-1, 0, 0, 0, 0, 0, 0, 0, 0, advance);
    }

    private Glyph rasterize(int cp) {
        if (!font.canDisplay(cp)) {
            return null;
        }
        String text = new String(Character.toChars(cp));
        GlyphVector vector = font.createGlyphVector(FRC, text);
        if (vector.getNumGlyphs() != 1 || vector.getGlyphCode(0) == font.getMissingGlyphCode()) {
            return null;
        }

        float advance = vector.getGlyphMetrics(0).getAdvanceX();
        Rectangle bounds = vector.getGlyphPixelBounds(0, FRC, 0f, 0f);
        if (bounds.width <= 0 || bounds.height <= 0) {
            return empty(advance);
        }

        int width = bounds.width + GLYPH_PAD * 2;
        int height = bounds.height + GLYPH_PAD * 2;
        int[] slot = allocate(width, height);
        if (slot == null) {
            if (!fullWarned) {
                fullWarned = true;
                ModCore.warn("Font %s ran out of atlas space (%d pages of %d px); text will be clipped", fontId, MAX_PAGES, PAGE_SIZE);
            }
            return empty(advance);
        }

        Page page = pages[slot[0]];
        int u = slot[1];
        int v = slot[2];
        Graphics2D graphics = page.image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
            graphics.setColor(Color.WHITE);
            graphics.setClip(u, v, width, height);
            // getGlyphPixelBounds is relative to the baseline, so move that baseline into our padded cell.
            graphics.drawGlyphVector(vector, u + GLYPH_PAD - bounds.x, v + GLYPH_PAD - bounds.y);
        } finally {
            graphics.dispose();
        }
        page.markDirty();
        return new Glyph(
                page.textureId,
                u / (float) PAGE_SIZE,
                v / (float) PAGE_SIZE,
                (u + width) / (float) PAGE_SIZE,
                (v + height) / (float) PAGE_SIZE,
                width,
                height,
                bounds.x - GLYPH_PAD,
                bounds.y - GLYPH_PAD,
                advance);
    }

    private int[] allocate(int width, int height) {
        if (width > PAGE_SIZE || height > PAGE_SIZE) {
            return null;
        }
        for (int i = 0; i < pageCount; i++) {
            int[] slot = pages[i].allocate(width, height);
            if (slot != null) {
                return new int[]{i, slot[0], slot[1]};
            }
        }
        if (pageCount >= MAX_PAGES) {
            return null;
        }
        Page page = new Page(pageCount);
        pages[pageCount] = page;
        pageCount++;
        int[] slot = page.allocate(width, height);
        return slot == null ? null : new int[]{page.index, slot[0], slot[1]};
    }

    private static final class Page {
        final int index;
        final int textureId;
        final BufferedImage image;
        // TYPE_INT_ARGB is backed by an int[]; upload the page directly without copying it again.
        final int[] pixels;
        int cursorX;
        int cursorY;
        int rowHeight;
        boolean dirty;

        Page(int index) {
            this.index = index;
            this.image = new BufferedImage(PAGE_SIZE, PAGE_SIZE, BufferedImage.TYPE_INT_ARGB);
            this.pixels = ((DataBufferInt) image.getRaster().getDataBuffer()).getData();
            this.textureId = GlStateManager.generateTexture();
            TextureUtil.allocateTexture(textureId, PAGE_SIZE, PAGE_SIZE);
            GlStateManager.bindTexture(textureId);
            setSampling();
        }

        private void setSampling() {
            // Filtering keeps the alpha edge when the renderer scales the glyph down.
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GlStateManager.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }

        int[] allocate(int width, int height) {
            if (cursorX + width > PAGE_SIZE) {
                cursorX = 0;
                cursorY += rowHeight;
                rowHeight = 0;
            }
            if (cursorY + height > PAGE_SIZE) {
                return null;
            }
            int[] result = new int[]{cursorX, cursorY};
            cursorX += width;
            if (height > rowHeight) {
                rowHeight = height;
            }
            return result;
        }

        void markDirty() {
            dirty = true;
        }

        boolean isDirty() {
            return dirty;
        }

        void upload() {
            for (int i = 0; i < pixels.length; i++) {
                int pixel = pixels[i];
                // AWT may leave RGB black in transparent pixels; the texture must be white + alpha.
                if ((pixel & 0xFF000000) != 0) {
                    pixels[i] = pixel | 0x00FFFFFF;
                }
            }
            TextureUtil.uploadTexture(textureId, pixels, PAGE_SIZE, PAGE_SIZE);
            // uploadTexture resets filtering to nearest and wrap to repeat.
            GlStateManager.bindTexture(textureId);
            setSampling();
            dirty = false;
        }
    }
}
