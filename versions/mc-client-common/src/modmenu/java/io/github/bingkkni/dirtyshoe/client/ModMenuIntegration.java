package io.github.bingkkni.dirtyshoe.client;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

// 只由已安装的模组菜单发现并加载
public final class ModMenuIntegration implements ModMenuApi {
    // 直接返回当前菜单的配置页
    @Override
    public ConfigScreenFactory<DirtyShoeConfigScreen> getModConfigScreenFactory() {
        return DirtyShoeConfigScreen::new;
    }
}
