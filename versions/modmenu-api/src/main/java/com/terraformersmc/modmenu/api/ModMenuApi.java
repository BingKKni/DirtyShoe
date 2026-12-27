package com.terraformersmc.modmenu.api;

// 可选配置入口的编译期签名
public interface ModMenuApi {
    // 获取配置界面工厂
    ConfigScreenFactory<?> getModConfigScreenFactory();
}
