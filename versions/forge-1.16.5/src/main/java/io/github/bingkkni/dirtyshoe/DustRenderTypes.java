package io.github.bingkkni.dirtyshoe;

import net.minecraft.client.renderer.RenderState;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.vertex.DefaultVertexFormats;
import net.minecraft.client.renderer.vertex.VertexFormat;
import net.minecraft.util.ResourceLocation;
import org.lwjgl.opengl.GL11;

final class DustRenderTypes extends RenderType {
    private DustRenderTypes(String name, VertexFormat format, int mode, int bufferSize, boolean affectsCrumbling, boolean sortOnUpload, Runnable setup, Runnable clear) {
        super(name, format, mode, bufferSize, affectsCrumbling, sortOnUpload, setup, clear);
    }

    static RenderType armor(ResourceLocation texture) {
        State state = State.builder()
            .setTextureState(new TextureState(texture, false, false))
            .setTransparencyState(TRANSLUCENT_TRANSPARENCY)
            .setDiffuseLightingState(DIFFUSE_LIGHTING)
            .setAlphaState(NO_ALPHA)
            .setCullState(NO_CULL)
            .setLightmapState(LIGHTMAP)
            .setOverlayState(OVERLAY)
            .setWriteMaskState(COLOR_WRITE)
            .setLayeringState(VIEW_OFFSET_Z_LAYERING)
            .createCompositeState(false);
        return create("dirtyshoe_armor_dust", DefaultVertexFormats.NEW_ENTITY, GL11.GL_QUADS, 256, false, true, state);
    }
}
