package cam72cam.mod.render.font;

import cam72cam.mod.ModCore;
import cam72cam.mod.resource.Identifier;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureUtil;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;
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

public final class TTFFontRenderer extends FontRenderer {
    private static final int FONT_PX = 28;
    // Glyphs are rasterized at 28px, then drawn at half size to match vanilla's text size.
    private static final float SCALE = 0.5F;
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
    // These are the colours of the pass started by FontRenderer.renderString(), not the current § colour.
    private float baseRed, baseGreen, baseBlue, baseAlpha;
    private Glyph[][] glyphs = new Glyph[0x1100][];
    private final Page[] pages = new Page[MAX_PAGES];
    private int pageCount;
    private Glyph replacementGlyph;
    private boolean styleWarned;
    private boolean fullWarned;
    private final Set<Integer> missingWarned = new HashSet<>();

    TTFFontRenderer(GameSettings settings, TextureManager textureManager, Identifier fontId) {
        // FontRenderer's constructor wants an atlas even though we never use its glyphs.
        super(settings, new ResourceLocation("textures/font/ascii.png"), textureManager, false);
        this.fontId = fontId;
        this.font = readFont(fontId);
        updateLineMetrics();
    }

    private static java.awt.Font readFont(Identifier id) {
        try (InputStream stream = id.getResourceStream()) {
            if (stream == null) {
                throw new IOException("missing resource");
            }
            return java.awt.Font.createFont(java.awt.Font.TRUETYPE_FONT, stream)
                    .deriveFont(java.awt.Font.PLAIN, (float) FONT_PX);
        } catch (IOException | FontFormatException e) {
            throw new RuntimeException("Unable to load TTF font " + id, e);
        }
    }

    private void updateLineMetrics() {
        LineMetrics metrics = font.getLineMetrics("Ag", FRC);
        ascent = (int) Math.ceil(metrics.getAscent());
        FONT_HEIGHT = Math.round((ascent + (float) Math.ceil(metrics.getDescent())) * SCALE);
    }

    void reload() {
        java.awt.Font newFont;
        try {
            newFont = readFont(fontId);
        } catch (RuntimeException e) {
            ModCore.catching(e, "Failed to reload TTF font %s", fontId);
            return;
        }

        dropAtlas();
        font = newFont;
        updateLineMetrics();
    }

    private void dropAtlas() {
        for (int i = 0; i < pageCount; i++) {
            TextureUtil.deleteTexture(pages[i].textureId);
            pages[i] = null;
        }
        pageCount = 0;
        glyphs = new Glyph[0x1100][];
        replacementGlyph = null;
        styleWarned = false;
        fullWarned = false;
        missingWarned.clear();
    }

    @Override
    protected void setColor(float red, float green, float blue, float alpha) {
        baseRed = red;
        baseGreen = green;
        baseBlue = blue;
        baseAlpha = alpha;
        super.setColor(red, green, blue, alpha);
    }

    @Override
    protected void enableAlpha() {
        // AWT already bakes coverage into the texture alpha; blending keeps those edge pixels.
        GlStateManager.enableBlend();
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA,
                GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GlStateManager.enableAlpha();
        // Don't let vanilla's 0.1 cutoff throw away the faint antialiased fringe.
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.0F);
    }

    @Override
    public int getStringWidth(String text) {
        int width = 0;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '§') {
                if (i < text.length()) {
                    i += Character.charCount(text.codePointAt(i));
                }
                continue;
            }
            if (!isSkippable(cp)) {
                width += getGlyph(cp).advance;
            }
        }
        return width;
    }

    @Override
    public int getCharWidth(char character) {
        if (character == '§') {
            return -1;
        }
        // Vanilla's wrapping helpers still walk chars; don't count the halves of a surrogate pair.
        if (Character.isSurrogate(character) || isSkippable(character)) {
            return 0;
        }
        return getGlyph(character).advance;
    }

    @Override
    protected void renderStringAtPos(String text, boolean shadow) {
        // Build all missing glyphs first, then upload them in one pass. The draw loop below only reads them.
        prepare(text);

        boolean underline = false;
        boolean strikethrough = false;
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            if (cp == '§') {
                if (i >= text.length()) {
                    break;
                }
                int codePoint = text.codePointAt(i);
                i += Character.charCount(codePoint);
                if (codePoint > 0xFFFF) {
                    continue;
                }
                char code = Character.toLowerCase((char) codePoint);
                if (code == 'r') {
                    underline = false;
                    strikethrough = false;
                    GlStateManager.color(baseRed, baseGreen, baseBlue, baseAlpha);
                } else if (code == 'n') {
                    underline = true;
                } else if (code == 'm') {
                    strikethrough = true;
                } else if (code == 'l' || code == 'o') {
                    // Only the regular face is loaded; don't fake bold or italic.
                    warnStyleOnce();
                } else {
                    int rgb = getColorCode(code);
                    if (rgb >= 0) {
                        underline = false;
                        strikethrough = false;
                        if (shadow) {
                            rgb = (rgb & 0xFCFCFC) >> 2;
                        }
                        GlStateManager.color((rgb >> 16 & 255) / 255.0F,
                                (rgb >> 8 & 255) / 255.0F,
                                (rgb & 255) / 255.0F, baseAlpha);
                    }
                }
                continue;
            }

            if (isSkippable(cp)) {
                continue;
            }

            Glyph glyph = getGlyph(cp);
            if (glyph.width > 0 && glyph.height > 0) {
                drawGlyph(glyph);
            }

            // doDraw() reads these two private flags; the remaining vanilla styles are intentionally unused.
            underlineStyle = underline;
            strikethroughStyle = strikethrough;
            super.doDraw(glyph.advance);
        }
    }

    private void prepare(String text) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\u00a7') {
                if (i < text.length()) {
                    i += Character.charCount(text.codePointAt(i));
                }
                continue;
            }
            if (!isSkippable(cp)) {
                getGlyph(cp);
            }
        }

        for (int i = 0; i < pageCount; i++) {
            if (pages[i].isDirty()) {
                pages[i].upload();
            }
        }
    }

    private void warnStyleOnce() {
        if (!styleWarned) {
            styleWarned = true;
            ModCore.warn("Font %s has only a regular face; ignoring §l/§o", fontId);
        }
    }

    private static boolean isSkippable(int cp) {
        if (Character.isISOControl(cp)) {
            return true;
        }
        int type = Character.getType(cp);
        // Combining marks and zero-width format characters have no standalone bitmap in this simple renderer.
        if (type == Character.FORMAT || type == Character.NON_SPACING_MARK || type == Character.ENCLOSING_MARK) {
            return true;
        }
        return cp >= 0x1F3FB && cp <= 0x1F3FF; // skin-tone modifiers
    }

    private Glyph getGlyph(int cp) {
        int block = cp >>> 8;
        if (block < 0 || block >= glyphs.length) {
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

    private static Glyph empty(int advance) {
        return new Glyph(-1, 0, 0, 0, 0, 0, 0, advance);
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

        int advance = Math.round(vector.getGlyphMetrics(0).getAdvanceX() * SCALE);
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
        return new Glyph(slot[0], u, v, width, height,
                bounds.x - GLYPH_PAD, bounds.y - GLYPH_PAD, advance);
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

    private void drawGlyph(Glyph glyph) {
        Page page = pages[glyph.page];
        GlStateManager.bindTexture(page.textureId);

        float x0 = posX + glyph.bearingX * SCALE;
        float y0 = posY + (ascent + glyph.bearingY) * SCALE;
        float x1 = x0 + glyph.width * SCALE;
        float y1 = y0 + glyph.height * SCALE;
        float u0 = glyph.u / (float) PAGE_SIZE;
        float v0 = glyph.v / (float) PAGE_SIZE;
        float u1 = (glyph.u + glyph.width) / (float) PAGE_SIZE;
        float v1 = (glyph.v + glyph.height) / (float) PAGE_SIZE;

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(x0, y0, 0).tex(u0, v0).endVertex();
        buffer.pos(x0, y1, 0).tex(u0, v1).endVertex();
        buffer.pos(x1, y1, 0).tex(u1, v1).endVertex();
        buffer.pos(x1, y0, 0).tex(u1, v0).endVertex();
        tessellator.draw();
    }

    private static final class Glyph {
        final int page;
        final int u;
        final int v;
        final int width;
        final int height;
        // Offset from the pen position to the top-left of the bitmap, relative to the baseline.
        final int bearingX;
        final int bearingY;
        final int advance;

        Glyph(int page, int u, int v, int width, int height, int bearingX, int bearingY, int advance) {
            this.page = page;
            this.u = u;
            this.v = v;
            this.width = width;
            this.height = height;
            this.bearingX = bearingX;
            this.bearingY = bearingY;
            this.advance = advance;
        }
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
            // The 50% draw needs filtering for the alpha edge; nearest would drop the antialiasing.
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
