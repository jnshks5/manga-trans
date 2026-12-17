package com.mangatrans

import android.content.Context

/** 앱 설정. 접근성 서비스와 설정 화면이 함께 읽고 씁니다. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var sourceLang: SourceLang
        get() = SourceLang.fromCode(prefs.getString("lang", SourceLang.JA.code))
        set(v) = prefs.edit().putString("lang", v.code).apply()

    var engine: Engine
        get() = if (prefs.getString("engine", "claude") == "local") Engine.LOCAL else Engine.CLAUDE
        set(v) = prefs.edit().putString("engine", if (v == Engine.LOCAL) "local" else "claude").apply()

    var apiKey: String
        get() = prefs.getString("apiKey", "") ?: ""
        set(v) = prefs.edit().putString("apiKey", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL)?.takeIf { it.isNotBlank() } ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v.trim()).apply()

    enum class Engine { CLAUDE, LOCAL }

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
    }
}

enum class SourceLang(val code: String, val displayName: String) {
    JA("ja", "일본어"),
    EN("en", "영어");

    companion object {
        fun fromCode(code: String?) = entries.firstOrNull { it.code == code } ?: JA
    }
}
