package io.github.bingkkni.dirtyshoe;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

@Mod("dirtyshoe")
public final class DirtyShoeMod {
    public DirtyShoeMod() {
        DirtyShoeNetwork.init();
        DirtyShoeServer.register(MinecraftForge.EVENT_BUS);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            // The physical-client bootstrap is not linked into server bytecode.
            try { Class.forName("io.github.bingkkni.dirtyshoe.ClientBootstrap").getMethod("init").invoke(null); }
            catch (ReflectiveOperationException ex) { throw new IllegalStateException("Cannot initialize physical client", ex); }
        }
    }
}
