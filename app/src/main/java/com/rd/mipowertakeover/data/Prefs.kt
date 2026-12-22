package com.rd.mipowertakeover.data

import android.content.Context
import androidx.core.content.edit
import com.rd.mipowertakeover.policy.PolicyOptions
import com.rd.mipowertakeover.policy.PowerPolicy

/** 保存使用者選擇與套用前的原始值 */
class Prefs(context: Context) {

    private val sp = context.getSharedPreferences("config", Context.MODE_PRIVATE)

    /** null = 從未設定過（第一次啟動） */
    var targets: Set<String>?
        get() = sp.getStringSet(KEY_TARGETS, null)?.toSet()
        set(v) = sp.edit { putStringSet(KEY_TARGETS, v) }

    var options: PolicyOptions
        get() = PolicyOptions(
            disableNativeFreezer = sp.getBoolean("opt_freezer", true),
            disablePhantomKiller = sp.getBoolean("opt_phantom", true),
            disablePowerKeeper = sp.getBoolean("opt_powerkeeper", false),
            disableJoyose = sp.getBoolean("opt_joyose", false),
        )
        set(v) = sp.edit {
            putBoolean("opt_freezer", v.disableNativeFreezer)
            putBoolean("opt_phantom", v.disablePhantomKiller)
            putBoolean("opt_powerkeeper", v.disablePowerKeeper)
            putBoolean("opt_joyose", v.disableJoyose)
        }

    /** 第一次套用前是否已保存原始的 MILLET_NO_RESTRICT_APP */
    val hasOriginalMillet get() = sp.contains(KEY_ORIG_MILLET)

    /** 原始值；原本不存在時存成空字串 */
    val originalMillet: String? get() = sp.getString(KEY_ORIG_MILLET, null)

    fun saveOriginalMillet(value: String?) = sp.edit {
        putString(KEY_ORIG_MILLET, value?.trim()?.takeUnless { it == "null" }.orEmpty())
    }

    fun clearOriginalMillet() = sp.edit { remove(KEY_ORIG_MILLET) }

    /** 曾經套用過的套件（還原時要一併處理已取消勾選的） */
    var appliedTargets: Set<String>
        get() = sp.getStringSet(KEY_APPLIED, emptySet())!!.toSet()
        set(v) = sp.edit { putStringSet(KEY_APPLIED, v) }

    /** 我們改過「自動啟動」的套件 -> 原本的模式 */
    var autostart: Map<String, String>
        get() = sp.getStringSet("autostart", emptySet())!!
            .associate { it.substringBefore('=') to it.substringAfter('=') }
        set(v) = sp.edit { putStringSet("autostart", v.map { "${it.key}=${it.value}" }.toSet()) }

    /** 第一次套用時的開機次數；還沒重開機前，提醒使用者重開一次 */
    var appliedBootCount: Int
        get() = sp.getInt("applied_boot", -1)
        set(v) = sp.edit { putInt("applied_boot", v) }

    /** 必要套件 + 使用者勾選的套件 */
    fun allTargets(): List<String> =
        (PowerPolicy.CORE_PACKAGES + (targets ?: emptySet())).distinct()

    private companion object {
        const val KEY_TARGETS = "targets"
        const val KEY_ORIG_MILLET = "orig_millet"
        const val KEY_APPLIED = "applied_targets"
    }
}
