package cam72cam.mod.render.font;

import cam72cam.mod.event.ClientEvents;
import cam72cam.mod.resource.Identifier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class Font {
    private static final Map<Identifier, Font> loaded = new HashMap<>();

    static {
        // The renderer isn't registered with vanilla's reload listeners, so follow UMC's reload event.
        ClientEvents.RELOAD.subscribe(() -> loaded.values().forEach(font -> {
            if (font.internal instanceof UMCFontRenderer) {
                ((UMCFontRenderer) font.internal).reload();
            }
        }));
    }

    public static final Font Test = Font.load(new Identifier("universalmodcore", "fonts/notosansmath-regular.ttf"));
    public static final Font VANILLA = Test;
//    public static final Font VANILLA = new Font(Minecraft.getMinecraft().fontRenderer);

    @ApiStatus.Internal
    public final FontRenderer internal;

    private Font(FontRenderer internal) {
        this.internal = internal;
    }

    public static Font load(Identifier loc) {
        if (!loc.getPath().toLowerCase(Locale.ROOT).endsWith(".ttf")) {
            throw new IllegalArgumentException(loc.getPath() + " is not a ttf font file.");
        }

        Font font = loaded.get(loc);
        if (font == null) {
            Minecraft mc = Minecraft.getMinecraft();
            font = new Font(new UMCFontRenderer(mc.gameSettings, mc.getTextureManager(), loc.toString(), new TTFGlyphProvider(loc)));
            loaded.put(loc, font);
        }
        return font;
    }

    public int getLineHeight() {
        return internal.FONT_HEIGHT;
    }
}
