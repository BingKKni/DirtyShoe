package io.github.bingkkni.dirtyshoe;

import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.Identifier;

public interface TextureManagerAccess {
    AbstractTexture dirtyshoe$getLoadedTexture(Identifier id);
}
