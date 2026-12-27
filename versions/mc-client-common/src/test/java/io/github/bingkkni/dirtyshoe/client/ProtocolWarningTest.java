package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 两组聊天事件接口共用的原版组件、交互范围与版本选择验证
final class ProtocolWarningTest {
    // 直接检查翻译键和原版颜色，不依赖测试机当前语言
    private static void assertText(Component text, String key, ChatFormatting color) {
        assertEquals(key, assertInstanceOf(TranslatableContents.class, text.getContents()).getKey());
        assertEquals(TextColor.fromLegacyFormat(color), text.getStyle().getColor());
    }

    // 正文和悬浮提示不应携带点击或悬浮事件
    private static void assertPassive(Component text) {
        assertNull(text.getStyle().getClickEvent());
        assertNull(text.getStyle().getHoverEvent());
    }

    // 两组原版交互事件在能独立初始化游戏版本和注册表的客户端测试中验证
    static void assertOlderClient() {
        Component body = ProtocolWarning.message(Integer.MAX_VALUE);
        Component link;
        Component hover;

        assertText(body, "dirtyshoe.protocol.client_older", ChatFormatting.RED);
        assertPassive(body);
        assertEquals(1, body.getSiblings().size());
        link = body.getSiblings().get(0);
        assertText(link, "dirtyshoe.protocol.download", ChatFormatting.YELLOW);
        assertTrue(link.getSiblings().isEmpty());
        hover = ProtocolEventAssertions.checkDownload(link.getStyle());
        assertText(hover, "dirtyshoe.protocol.hover", ChatFormatting.GREEN);
        assertPassive(hover);
        assertTrue(hover.getSiblings().isEmpty());
    }

    // 较新客户端不展示下载入口，极值比较也不能因差值溢出而反向
    @Test
    void newerClientHasOnlyPlainRedText() {
        Component body;

        for (int protocol : new int[] { 1, Integer.MIN_VALUE }) {
            body = ProtocolWarning.message(protocol);
            assertText(body, "dirtyshoe.protocol.client_newer", ChatFormatting.RED);
            assertPassive(body);
            assertTrue(body.getSiblings().isEmpty());
        }
    }

    // 相同协议不产生空白聊天行
    @Test
    void matchingProtocolProducesNoMessage() {
        assertNull(ProtocolWarning.message(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
    }

    // 固定下载地址与参数顺序，仅中间的本机版本允许变化
    static String expectedUrl(String encodedVersion) {
        return "https://www.curseforge.com/minecraft/mc-mods/dirtyshoe/files/all?page=1&pageSize=20&version="
            + encodedVersion + "&showAlphaFiles=hide";
    }

    // 保留补丁版本，特殊字符不能插入额外查询参数或片段
    @Test
    void downloadQueryEncodesOnlyTheGameVersion() {
        assertEquals(expectedUrl("26.2"), ProtocolWarning.downloadUrl("26.2"));
        assertEquals(expectedUrl("26.4.1"), ProtocolWarning.downloadUrl("26.4.1"));
        assertEquals(expectedUrl("26.2+%2B%26page%3D9%23x"), ProtocolWarning.downloadUrl("26.2 +&page=9#x"));
    }
}
