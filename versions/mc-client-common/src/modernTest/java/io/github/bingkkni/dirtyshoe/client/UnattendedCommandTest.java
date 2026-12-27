package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.mixin.UnattendedCommandMixin;
import java.lang.reflect.Method;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 以各代际实际游戏类校验点击命令入口和可取消的头部注入
class UnattendedCommandTest {
    // 目标和注入参数必须同步，避免点击事件绕过单边命令
    @Test
    void sendUnattendedCommandHasCancellableHead() throws ReflectiveOperationException {
        Method target = ClientPacketListener.class.getDeclaredMethod("sendUnattendedCommand", String.class, Screen.class);
        Method hook = UnattendedCommandMixin.class.getDeclaredMethod("dirtyshoe$sendUnattendedCommand",
            String.class, Screen.class, CallbackInfo.class);
        Inject inject = hook.getAnnotation(Inject.class);

        assertEquals(void.class, target.getReturnType());
        assertEquals(target.getName(), inject.method()[0]);
        assertEquals("HEAD", inject.at()[0].value());
        assertTrue(inject.cancellable());
    }
}
