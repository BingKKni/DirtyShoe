package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

// 验证 1.21.11 和 26.x 的原版事件记录
final class ProtocolEventAssertions {
    private ProtocolEventAssertions() {}

    // 直接读取原版点击网址与悬浮内容，网址必须对应本机游戏版本
    static Component checkDownload(Style link) {
        ClickEvent.OpenUrl click = assertInstanceOf(ClickEvent.OpenUrl.class, link.getClickEvent());
        HoverEvent.ShowText hover = assertInstanceOf(HoverEvent.ShowText.class, link.getHoverEvent());

        assertEquals(ClickEvent.Action.OPEN_URL, click.action());
        assertEquals(ProtocolWarningTest.expectedUrl(SharedConstants.getCurrentVersion().name()), click.uri().toString());
        assertEquals(HoverEvent.Action.SHOW_TEXT, hover.action());
        return hover.value();
    }
}
