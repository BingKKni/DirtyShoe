package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import static org.junit.jupiter.api.Assertions.assertEquals;

// 验证 1.20.1 和 1.21.1 的原版动作与事件载荷
final class ProtocolEventAssertions {
    private ProtocolEventAssertions() {}

    // 直接读取原版点击网址与悬浮内容，网址必须对应本机游戏版本
    static Component checkDownload(Style link) {
        ClickEvent click = link.getClickEvent();
        HoverEvent hover = link.getHoverEvent();

        assertEquals(ClickEvent.Action.OPEN_URL, click.getAction());
        assertEquals(ProtocolWarningTest.expectedUrl(SharedConstants.getCurrentVersion().getName()), click.getValue());
        assertEquals(HoverEvent.Action.SHOW_TEXT, hover.getAction());
        return hover.getValue(HoverEvent.Action.SHOW_TEXT);
    }
}
