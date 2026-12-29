/*
 * Harmony ZL — MobileGL renderer (from HarmonyFCL's no-Vulkan build)
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.movtery.zalithlauncher.game.renderer.renderers

import com.movtery.zalithlauncher.game.renderer.RendererInterface
import com.movtery.zalithlauncher.path.PathManager
import java.io.File

/**
 * MobileGL：GLSL → glslang → SPIR-V → SPIRV-Cross → ESSL 的完整 GL 状态机转译层。
 * 26.3 起游戏的 OpenGL 路径也使用 ShaderC 编译 shader，MobileGlues 在该区间会黑屏。
 *
 * 随包的 libMobileGL.so 来自 HarmonyFCL，已源码级裁掉 DirectVulkan 后端与 Vulkan 依赖，
 * 只走 DirectGLES，因此不会在鸿蒙容器里 dlopen libvulkan.so。
 */
object MobileGLRenderer : RendererInterface {
    const val ID = "2e5a7c14-9d38-4b6f-a0e7-3c81f5d92b46"

    override fun getRendererId(): String = "opengles3_mobilegl"

    override fun getUniqueIdentifier(): String = ID

    override fun getRendererName(): String = "MobileGL"

    override fun getRendererSummary(): String = "OpenGL 4.6"

    /** 26.3 的快照同样需要 MobileGL */
    override fun getMinMCVersion(): String = "26.3-snapshot-1"

    override fun getDisplayMinMCVersion(): String = "26.3"

    override fun getRendererEnv(): Lazy<Map<String, String>> = lazy {
        mapOf(
            // 与 ZL 的 opengles* 桥接路径对齐：EGL 用系统 libEGL，GL 入口由 LWJGL 直接加载
            // libMobileGL.so（org.lwjgl.opengl.libname）；ES3 上下文由这个值指定。
            "LIBGL_ES" to "3",
            "SDL_OPENGL_LIBRARY" to File(PathManager.DIR_NATIVE_LIB, "libMobileGL.so").absolutePath
        )
    }

    override fun getDlopenLibrary(): Lazy<List<String>> = lazy { emptyList() }

    override fun getRendererLibrary(): String = "libMobileGL.so"

    /** 不设置 POJAVEXEC_EGL：沿用系统 EGL，与 HarmonyFCL 的 MobileGL 行为一致 */
    override fun getRendererEGL(): String? = null
}
