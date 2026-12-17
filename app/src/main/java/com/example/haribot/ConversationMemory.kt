package com.example.haribot

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

// 대화 기록을 기기에 저장해 다음 대화에서도 이어지게 하는 기억 저장소
class ConversationMemory(context: Context) {

    private val prefs = context.getSharedPreferences("hari_memory", Context.MODE_PRIVATE)

    // 한 번의 대화 차례(사용자 말 또는 하리 답)를 기록한다
    fun addTurn(role: String, text: String) {
        val turns = loadTurns()
        turns.put(JSONObject().apply {
            put("role", role)
            put("text", text)
        })
        // 최근 40개 차례만 남겨 오래된 기록은 지운다
        val trimmed = JSONArray()
        val start = maxOf(0, turns.length() - 40)
        for (i in start until turns.length()) trimmed.put(turns.getJSONObject(i))
        prefs.edit().putString(KEY_TURNS, trimmed.toString()).apply()
    }

    // 저장된 대화 차례를 모두 불러온다
    fun loadTurns(): JSONArray {
        val raw = prefs.getString(KEY_TURNS, "[]") ?: "[]"
        return try {
            JSONArray(raw)
        } catch (_: Exception) {
            JSONArray()
        }
    }

    // 요약된 사용자 프로필을 불러온다
    fun loadProfile(): String = prefs.getString(KEY_PROFILE, "") ?: ""

    // 요약된 사용자 프로필을 저장한다
    fun saveProfile(profile: String) {
        prefs.edit().putString(KEY_PROFILE, profile).apply()
    }

    // 기억을 모두 지운다
    fun clear() {
        prefs.edit().remove(KEY_TURNS).remove(KEY_PROFILE).apply()
    }

    companion object {
        private const val KEY_TURNS = "turns"
        private const val KEY_PROFILE = "profile"
    }
}
