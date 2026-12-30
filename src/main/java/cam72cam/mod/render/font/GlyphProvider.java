package cam72cam.mod.render.font;

interface GlyphProvider extends AutoCloseable {
    float getFontHeightPx();

    float getAscent();

    Glyph getGlyph(int codepoint);

    void flush();

    void reload();

    @Override
    void close();
}
