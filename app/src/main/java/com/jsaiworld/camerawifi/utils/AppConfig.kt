package com.jsaiworld.camerawifi.utils

import android.content.Context
import com.jsaiworld.camerawifi.model.DeviceProfile
import org.json.JSONArray

/**
 * 设备配对配置的持久化存储（SharedPreferences + JSON）。
 *
 * - 支持多套 profile（自己一块表 + 给别人配的表/相机）。
 * - 读取“激活”的那套作为当前运行配置。
 * - 首次运行用 defaultA6100() 播种，保证现有手表体验完全不变。
 *
 * 每个方法都接收 Context，按需解析 SharedPreferences，无需预先 init。
 * 任何组件需要配置时直接调用 getActiveProfile(ctx) 即可。
 */
object AppConfig {
    private const val PREFS_NAME = "a6100remote_config"
    private const val KEY_PROFILES = "profiles_json"
    private const val KEY_ACTIVE = "active_profile_id"
    // 配置 schema 版本：改了 DeviceProfile.defaultA6100() 的按键/相机绑定后，
    // 递增此值即可强制覆盖手表上的旧缓存（否则旧 SharedPreferences 会一直用老的 madev 单轴绑定）。
    private const val CONFIG_VERSION = 2
    private const val KEY_CONFIG_VERSION = "config_version"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 首次运行时播种默认 A6100 配置并设为激活（幂等，可安全重复调用） */
    fun init(ctx: Context) {
        val p = prefs(ctx)
        val ver = p.getInt(KEY_CONFIG_VERSION, 0)
        // 首次(无 profiles) 或 schema 版本落后 -> 用最新 default 覆盖（保留其他 id 的 profile）
        if (p.getString(KEY_PROFILES, null) == null || ver < CONFIG_VERSION) {
            val def = DeviceProfile.defaultA6100()
            saveProfile(ctx, def)
            setActiveProfile(ctx, def.id)
            p.edit().putInt(KEY_CONFIG_VERSION, CONFIG_VERSION).apply()
        }
    }

    fun getProfiles(ctx: Context): List<DeviceProfile> {
        val raw = prefs(ctx).getString(KEY_PROFILES, "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        val list = mutableListOf<DeviceProfile>()
        for (i in 0 until arr.length()) {
            try { list.add(DeviceProfile.fromJson(arr.getJSONObject(i))) } catch (_: Exception) {}
        }
        return list
    }

    /** SetupActivity 用的别名 */
    fun getAllProfiles(ctx: Context): List<DeviceProfile> = getProfiles(ctx)

    fun getActiveProfile(ctx: Context): DeviceProfile {
        val activeId = prefs(ctx).getString(KEY_ACTIVE, "") ?: ""
        val list = getProfiles(ctx)
        return list.firstOrNull { it.id == activeId }
            ?: list.firstOrNull()
            ?: DeviceProfile.defaultA6100()
    }

    fun getActiveId(ctx: Context): String = getActiveProfile(ctx).id

    /** 新增或更新（按 id 覆盖） */
    fun saveProfile(ctx: Context, p: DeviceProfile) {
        val list = getProfiles(ctx).toMutableList()
        val idx = list.indexOfFirst { it.id == p.id }
        if (idx >= 0) list[idx] = p else list.add(p)
        persist(ctx, list)
    }

    /** SetupActivity 保存整份列表用 */
    fun saveAllProfiles(ctx: Context, list: List<DeviceProfile>) {
        persist(ctx, list)
    }

    fun deleteProfile(ctx: Context, id: String) {
        val list = getProfiles(ctx).filter { it.id != id }.toMutableList()
        persist(ctx, list)
        // 若删掉的是激活项，回退到第一个（或重新播种默认）
        if (getActiveId(ctx) == id) {
            if (list.isEmpty()) {
                val def = DeviceProfile.defaultA6100()
                saveProfile(ctx, def); setActiveProfile(ctx, def.id)
            } else {
                setActiveProfile(ctx, list.first().id)
            }
        }
    }

    fun setActiveProfile(ctx: Context, id: String) {
        prefs(ctx).edit().putString(KEY_ACTIVE, id).apply()
    }

    private fun persist(ctx: Context, list: List<DeviceProfile>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString(KEY_PROFILES, arr.toString()).apply()
    }
}
