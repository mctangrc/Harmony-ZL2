/*
 * Harmony ZL — HarmonyOS compatibility layer
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.movtery.zalithlauncher.game.renderer

import com.movtery.zalithlauncher.context.GlobalContext
import com.movtery.zalithlauncher.game.multirt.Runtime
import com.movtery.zalithlauncher.game.renderer.renderers.MobileGLRenderer
import com.movtery.zalithlauncher.game.renderer.renderers.MobileGluesRenderer
import com.movtery.zalithlauncher.game.renderer.renderers.NGGL4ESRenderer
import com.movtery.zalithlauncher.game.version.installed.Version
import com.movtery.zalithlauncher.game.version.installed.utils.isBiggerOrEqualVer
import com.movtery.zalithlauncher.utils.device.Architecture
import com.movtery.zalithlauncher.utils.logging.Logger
import java.io.File

/**
 * HarmonyOS（卓易通容器）兼容处理，行为与 HarmonyFCL 保持一致：
 *
 * 1. 三个渲染器按 MC 版本强制映射：
 *    - 1.17.1 及更早 → Krypton Wrapper
 *    - 1.18 ~ 26.2 → MobileGlues
 *    - 26.3 及以上（含 26.3 快照）→ MobileGL
 * 2. MC 26.2+ 每次启动前把 options.txt 的 preferredGraphicsBackend 写成 opengl，
 *    避免游戏自行探测/选择 Vulkan（麒麟 Maleoon 的 Vulkan 支持不完整）。
 * 3. arm64 + Java 17+ 强制追加 `-XX:+UnlockExperimentalVMOptions -XX:UseSVE=0`，
 *    关闭 SVE 向量化，避免卓易通内 Java 启动异常。
 */
object HarmonyCompat {
    private const val TAG = "HarmonyCompat"

    /** 与 HarmonyFCL 相同的两个 JVM 参数 */
    const val UNLOCK_EXPERIMENTAL = "-XX:+UnlockExperimentalVMOptions"
    const val DISABLE_SVE = "-XX:UseSVE=0"

    /** 认识 -XX:UseSVE 的最低 Java 主版本（Java 8 会直接报 Unrecognized VM option 退出） */
    private const val MIN_JAVA_FOR_SVE = 17

    /** MC 26.2 起游戏自带图形后端选择 */
    private const val MIN_MULTI_BACKEND_MC = "26.2"

    private val yearReleaseRegex = Regex("^(\\d{2})\\.(\\d+)(?:\\.(\\d+))?")
    private val weeklyRegex = Regex("^(\\d{2})w(\\d+)")
    private val legacyRegex = Regex("^1\\.(\\d+)")

    fun isArm64Device(): Boolean =
        Architecture.getDeviceArchitecture() == Architecture.ARCH_ARM64

    /** 当前 APK 是否带 MobileGL（仅 arm64 包带 libMobileGL.so） */
    fun isMobileGlAvailable(): Boolean = runCatching {
        File(GlobalContext.applicationInfo.nativeLibraryDir, "libMobileGL.so").isFile
    }.getOrDefault(false)

    /**
     * 根据 MC 版本给出 Harmony 推荐渲染器 ID；认不出的自定义版本名返回 null（不强行改写）。
     */
    fun recommendedRenderer(mcVersion: String?): String? {
        val raw = mcVersion?.trim().orEmpty()
        if (raw.isEmpty()) return null

        // 26.3 的快照/预发布版在版本比较器里排在 26.3 正式版之前，这里直接按 26.3 处理：
        // 它们同样走 ShaderC 编译 shader，留在 MobileGlues 上会黑屏。
        yearReleaseRegex.find(raw)?.let { m ->
            val major = m.groupValues[1].toIntOrNull() ?: return@let
            val minor = m.groupValues[2].toIntOrNull() ?: return@let
            return when {
                major >= 27 -> MobileGLRenderer.ID
                major == 26 && minor >= 3 -> if (isMobileGlAvailable()) MobileGLRenderer.ID else MobileGluesRenderer.ID
                major >= 26 -> MobileGluesRenderer.ID
                else -> NGGL4ESRenderer.ID
            }
        }

        weeklyRegex.find(raw)?.let { m ->
            val year = m.groupValues[1].toIntOrNull() ?: return@let
            val week = m.groupValues[2].toIntOrNull() ?: 0
            return when {
                year >= 27 -> if (isMobileGlAvailable()) MobileGLRenderer.ID else MobileGluesRenderer.ID
                year >= 22 -> MobileGluesRenderer.ID
                year == 21 -> if (week >= 37) MobileGluesRenderer.ID else NGGL4ESRenderer.ID
                else -> NGGL4ESRenderer.ID
            }
        }

        legacyRegex.find(raw)?.let { m ->
            val minor = m.groupValues[1].toIntOrNull() ?: return@let
            return if (minor >= 18) MobileGluesRenderer.ID else NGGL4ESRenderer.ID
        }

        return null
    }

    /**
     * 启动前按 Harmony 映射写入实例自己的渲染器（并持久化，设置页会同步显示）。
     */
    fun applyRecommendedRenderer(version: Version): String {
        val current = version.getRenderer()
        val mcVersion = version.getVersionInfo()?.minecraftVersion ?: version.getVersionName()
        val target = recommendedRenderer(mcVersion) ?: return current
        if (current != target) {
            val config = version.getVersionConfig()
            config.renderer = target
            runCatching { config.save() }.onFailure {
                Logger.warning(TAG, "Failed to save recommended renderer for ${version.getVersionName()}", it)
            }
            Logger.info(TAG, "Renderer for ${version.getVersionName()} (MC $mcVersion) switched from $current to $target")
        }
        return target
    }

    /** 该 MC 版本是否属于"必须强制 OpenGL、不得探测 Vulkan"的范围（26.2+） */
    fun needsForceOpenGl(mcVersion: String?): Boolean {
        val raw = mcVersion?.trim().orEmpty()
        if (raw.isEmpty()) return false
        return runCatching { raw.isBiggerOrEqualVer(MIN_MULTI_BACKEND_MC) }
            .getOrElse {
                val yearMatch = yearReleaseRegex.find(raw)
                if (yearMatch != null) {
                    val major = yearMatch.groupValues[1].toIntOrNull() ?: 0
                    val minor = yearMatch.groupValues[2].toIntOrNull() ?: 0
                    major > 26 || (major == 26 && minor >= 2)
                } else {
                    // 26wXXa 这类快照号：仅 26.2 之后的快照需要强制 OpenGL
                    val weekly = weeklyRegex.find(raw)
                    if (weekly == null) false else {
                        val year = weekly.groupValues[1].toIntOrNull() ?: 0
                        val week = weekly.groupValues[2].toIntOrNull() ?: 0
                        year > 26 || (year == 26 && week >= 10)
                    }
                }
            }
    }

    /**
     * 在启动 JVM 之前先落盘 options.txt，确保 26.2+ 在读取配置阶段就看到 opengl。
     * 强制 OpenGL 时每次启动都写一次（玩家在游戏内改成 Vulkan 也会被纠正）。
     */
    fun prepareOptionsForLaunch(version: Version) {
        val mcVersion = version.getVersionInfo()?.minecraftVersion ?: version.getVersionName()
        if (!needsForceOpenGl(mcVersion)) return
        val optionsFile = File(version.getGameDir(), "options.txt")
        runCatching {
            optionsFile.parentFile?.takeIf { !it.exists() }?.mkdirs()
            val lines = if (optionsFile.isFile) optionsFile.readLines().toMutableList() else mutableListOf()
            val key = "preferredGraphicsBackend"
            val newLine = "$key:\"opengl\""
            var replaced = false
            for (i in lines.indices) {
                if (lines[i].substringBefore(':').trim() == key) {
                    lines[i] = newLine
                    replaced = true
                }
            }
            if (!replaced) lines.add(newLine)
            val tmp = File(optionsFile.parentFile, "${optionsFile.name}.harmony.tmp")
            tmp.writeText(lines.joinToString("\n"))
            if (!tmp.renameTo(optionsFile)) {
                optionsFile.writeText(lines.joinToString("\n"))
                tmp.delete()
            }
            Logger.info(TAG, "Forced preferredGraphicsBackend=opengl for ${version.getVersionName()} (MC $mcVersion)")
        }.onFailure {
            Logger.warning(TAG, "Failed to force OpenGL backend for ${version.getVersionName()}", it)
        }
    }

    /**
     * 给 JVM 参数补上鸿蒙防闪退参数。只对 arm64 且 Java 17+ 生效：
     * Java 8 不认识 -XX:UseSVE，带上会直接启动失败。
     */
    fun applyJvmArgs(args: MutableList<String>, runtime: Runtime) {
        if (!isArm64Device() || runtime.javaVersion < MIN_JAVA_FOR_SVE) return
        appendIfMissing(args, UNLOCK_EXPERIMENTAL)
        appendIfMissing(args, DISABLE_SVE)
    }

    private fun appendIfMissing(args: MutableList<String>, arg: String) {
        if (args.none { it == arg }) args.add(0, arg)
    }
}
