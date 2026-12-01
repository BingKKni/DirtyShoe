package io.github.bingkkni.dirtyshoe;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;

@Mod("dirtyshoe")
public final class DirtyShoeMod {
    public DirtyShoeMod() {
        ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST,
            () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true));
        DirtyShoeNetwork.init();
        MinecraftForge.EVENT_BUS.register(DirtyShoeServer.class);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            try { Class.forName("io.github.bingkkni.dirtyshoe.ClientBootstrap").getMethod("init").invoke(null); }
            catch (ReflectiveOperationException ex) { throw new IllegalStateException("Cannot initialize physical client", ex); }
        });
    }
}
