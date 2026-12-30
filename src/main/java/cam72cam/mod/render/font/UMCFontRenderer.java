package cam72cam.mod.render.font;

import cam72cam.mod.ModCore;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.renderer.BufferBuilder;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.client.renderer.Tessellator;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.settings.GameSettings;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

public final class UMCFontRenderer extends FontRenderer {
    private static final float TARGET_HEIGHT = 16.0F;

    private final String name;
    private final GlyphProvider provider;
    private float scale;
    private float ascent;
    // These are the colours of the pass started by FontRenderer.renderString(), not the current § colour.
    private float baseRed, baseGreen, baseBlue, baseAlpha;
    private boolean styleWarned;

    UMCFontRenderer(GameSettings settings, TextureManager textureManager, String name, GlyphProvider provider) {
        // FontRenderer's constructor wants an atlas even though we never use its glyphs.
        super(settings, new ResourceLocation("textures/font/ascii.png"), textureManager, false);
        this.name = name;
        this.provider = provider;
        updateMetrics();
    }

    private void updateMetrics() {
        scale = TARGET_HEIGHT / provider.getFontHeightPx();
        ascent = provider.getAscent() * scale;
        FONT_HEIGHT = Math.round(provider.getFontHeightPx() * scale);
    }

    void reload() {
        provider.reload();
        updateMetrics();
        styleWarned = false;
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
        GlStateManager.tryBlendFuncSeparate(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GlStateManager.enableAlpha();
        // Don't let vanilla's 0.1 cutoff throw away the faint antialiased fringe.
        GlStateManager.alphaFunc(GL11.GL_GREATER, 0.0F);
    }

    private int glyphAdvance(Glyph glyph) {
        return Math.round(glyph.advance * scale);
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
                width += glyphAdvance(provider.getGlyph(cp));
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
        return glyphAdvance(provider.getGlyph(character));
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

            Glyph glyph = provider.getGlyph(cp);
            if (glyph.isVisible()) {
                drawGlyph(glyph);
            }

            // doDraw() reads these two private flags; the remaining vanilla styles are intentionally unused.
            underlineStyle = underline;
            strikethroughStyle = strikethrough;
            super.doDraw(glyphAdvance(glyph));
        }
    }

    private void prepare(String text) {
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
                provider.getGlyph(cp);
            }
        }
        provider.flush();
    }

    private void warnStyleOnce() {
        if (!styleWarned) {
            styleWarned = true;
            ModCore.warn("Font %s has only a regular face; ignoring §l/§o", name);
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

    private void drawGlyph(Glyph glyph) {
        GlStateManager.bindTexture(glyph.textureId);

        float x0 = posX + glyph.bearingX * scale;
        float y0 = posY + ascent + glyph.bearingY * scale;
        float x1 = x0 + glyph.width * scale;
        float y1 = y0 + glyph.height * scale;

        Tessellator tessellator = Tessellator.getInstance();
        BufferBuilder buffer = tessellator.getBuffer();
        buffer.begin(GL11.GL_QUADS, DefaultVertexFormats.POSITION_TEX);
        buffer.pos(x0, y0, 0).tex(glyph.u0, glyph.v0).endVertex();
        buffer.pos(x0, y1, 0).tex(glyph.u0, glyph.v1).endVertex();
        buffer.pos(x1, y1, 0).tex(glyph.u1, glyph.v1).endVertex();
        buffer.pos(x1, y0, 0).tex(glyph.u1, glyph.v0).endVertex();
        tessellator.draw();
    }
}
