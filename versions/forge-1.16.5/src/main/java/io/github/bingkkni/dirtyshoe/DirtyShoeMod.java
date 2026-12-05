package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.DirtyPermission;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import net.minecraftforge.server.permission.DefaultPermissionLevel;
import net.minecraftforge.server.permission.PermissionAPI;
import org.apache.commons.lang3.tuple.Pair;

@Mod("dirtyshoe")
public final class DirtyShoeMod {
    public DirtyShoeMod() {
        ModLoadingContext.get().registerExtensionPoint(ExtensionPoint.DISPLAYTEST,
            () -> Pair.of(() -> FMLNetworkConstants.IGNORESERVERONLY, (remote, isServer) -> true));
        FMLJavaModLoadingContext.get().getModEventBus().addListener(DirtyShoeMod::commonSetup);
        DirtyShoeNetwork.init();
        MinecraftForge.EVENT_BUS.register(DirtyShoeServer.class);
        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            try { Class.forName("io.github.bingkkni.dirtyshoe.ClientBootstrap").getMethod("init").invoke(null); }
            catch (ReflectiveOperationException ex) { throw new IllegalStateException("Cannot initialize physical client", ex); }
        });
    }

    private static void commonSetup(FMLCommonSetupEvent event) {
        event.enqueueWork(() -> {
            for (DirtyPermission p : DirtyPermission.values()) {
                PermissionAPI.registerNode(p.node,
                    p.defaultAllowInMultiplayer ? DefaultPermissionLevel.ALL : DefaultPermissionLevel.OP,
                    "DirtyShoe " + p.id);
            }
        });
    }
}
