package com.example.screentranslator

import android.content.Context

object Prefs {
    const val MODE_MANGA = "manga"
    const val MODE_NOVEL = "novel"
    const val MODEL_FAST = "claude-haiku-5-5"
    const val MODEL_QUALITY = "claude-sonnet-5-5"

    private fun sp(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun apiKey(c: Context) = sp(c).getString("apiKey", "") ?: ""
    fun targetLang(c: Context) = sp(c).getString("targetLang", "한국어") ?: "한국어"
    fun mode(c: Context) = sp(c).getString("mode", MODE_MANGA) ?: MODE_MANGA
    fun model(c: Context) = sp(c).getString("model", MODEL_FAST) ?: MODEL_FAST

    fun save(c: Context, apiKey: String, targetLang: String, mode: String, model: String) {
        sp(c).edit()
            .putString("apiKey", apiKey)
            .putString("targetLang", targetLang)
            .putString("mode", mode)
            .putString("model", model)
            .apply()
    }
}
