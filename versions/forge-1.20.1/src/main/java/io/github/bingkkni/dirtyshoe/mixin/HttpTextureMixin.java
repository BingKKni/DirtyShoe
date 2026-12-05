package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.DirtyTextures;
import net.minecraft.client.renderer.texture.HttpTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Retains an in-memory RGBA copy before HttpTexture.upload closes the decoded skin NativeImage. */
@Mixin(HttpTexture.class)
public abstract class HttpTextureMixin extends SimpleTexture implements DirtyTextures.CapturedSkin {
    @Unique
    private NativeImage dirtyshoe$image;

    private HttpTextureMixin() {
        super(null);
    }

    @Inject(method = "upload(Lcom/mojang/blaze3d/platform/NativeImage;)V", at = @At("HEAD"))
    private void dirtyshoe$capture(NativeImage image, CallbackInfo ci) {
        this.dirtyshoe$closeImage();
        if (image != null && image.format() == NativeImage.Format.RGBA) {
            NativeImage copy = new NativeImage(image.getWidth(), image.getHeight(), false);
            copy.copyFrom(image);
            this.dirtyshoe$image = copy;
        }
    }

    @Unique
    private void dirtyshoe$closeImage() {
        NativeImage img = this.dirtyshoe$image;
        this.dirtyshoe$image = null;
        if (img != null) {
            img.close();
        }
    }

    @Override
    public NativeImage dirtyshoe$getImage() {
        return this.dirtyshoe$image;
    }

    @Override
    public void close() {
        super.close();
        this.dirtyshoe$closeImage();
    }

    @Override
    public void releaseId() {
        super.releaseId();
        this.dirtyshoe$closeImage();
    }
}
