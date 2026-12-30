package cam72cam.mod.render.font;

final class Glyph {
    final int textureId;
    final float u0;
    final float v0;
    final float u1;
    final float v1;
    // Metrics are in the provider's native units; UMCFontRenderer applies the scale.
    final float width;
    final float height;
    final float bearingX;
    final float bearingY;
    final float advance;

    Glyph(int textureId, float u0, float v0, float u1, float v1,
          float width, float height, float bearingX, float bearingY, float advance) {
        this.textureId = textureId;
        this.u0 = u0;
        this.v0 = v0;
        this.u1 = u1;
        this.v1 = v1;
        this.width = width;
        this.height = height;
        this.bearingX = bearingX;
        this.bearingY = bearingY;
        this.advance = advance;
    }

    boolean isVisible() {
        return width > 0 && height > 0;
    }
}
