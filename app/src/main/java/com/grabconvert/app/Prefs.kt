package com.grabconvert.app

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf

/** Tiny settings store. Reads are reactive, so the UI updates the moment a value changes. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("prefs", Context.MODE_PRIVATE)
    private val m = mutableStateMapOf<String, String>().also { map ->
        sp.all.forEach { (k, v) -> map[k] = v.toString() }
    }

    fun s(k: String, d: String): String = m[k] ?: d
    fun b(k: String, d: Boolean): Boolean = (m[k] ?: d.toString()) == "true"
    fun put(k: String, v: Any) {
        m[k] = v.toString()
        sp.edit().putString(k, v.toString()).apply()
    }
    fun reset(vararg keys: String) {
        keys.forEach { m.remove(it); sp.edit().remove(it).apply() }
    }
}
