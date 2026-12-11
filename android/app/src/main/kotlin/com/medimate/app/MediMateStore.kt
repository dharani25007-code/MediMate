package com.medimate.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Persistent local store for server URL, session token, cached doses, and delivery deduplication. */
object MediMateStore {
  private const val PREFS_NAME = "medimate_native_prefs"
  private const val KEY_SERVER_URL = "server_url"
  private const val KEY_AUTH_TOKEN = "auth_token"
  private const val KEY_PREFS_JSON = "notif_prefs_json"
  private const val KEY_DOSES_JSON = "cached_doses_json"
  private const val KEY_LOW_STOCK_JSON = "cached_low_stock_json"
  private const val KEY_SENT_KEYS = "sent_notif_keys"
  private const val KEY_SCHEDULED_CODES = "scheduled_request_codes"
  private const val KEY_PENDING_ACTIONS = "pending_dose_actions"
  private const val KEY_PROMPTED_NOTIF = "prompted_notif_perm"

  private fun prefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun getServerUrl(context: Context): String {
    val raw = prefs(context).getString(KEY_SERVER_URL, null)?.trim().orEmpty()
    val fallback = context.getString(R.string.default_server_url)
    val chosen = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else fallback
    return chosen.trimEnd('/')
  }

  fun setServerUrl(context: Context, url: String) {
    val cleaned = url.trim().trimEnd('/')
    if (cleaned.startsWith("http://") || cleaned.startsWith("https://")) {
      prefs(context).edit().putString(KEY_SERVER_URL, cleaned).apply()
    }
  }

  fun getAuthToken(context: Context): String =
    prefs(context).getString(KEY_AUTH_TOKEN, "").orEmpty()

  fun setAuthToken(context: Context, token: String) {
    prefs(context).edit().putString(KEY_AUTH_TOKEN, token.trim()).apply()
  }

  fun getPrefsJson(context: Context): String =
    prefs(context).getString(KEY_PREFS_JSON, "{}").orEmpty()

  fun setPrefsJson(context: Context, json: String) {
    prefs(context).edit().putString(KEY_PREFS_JSON, json).apply()
  }

  fun getDosesJson(context: Context): String =
    prefs(context).getString(KEY_DOSES_JSON, "[]").orEmpty()

  fun setDosesJson(context: Context, json: String) {
    prefs(context).edit().putString(KEY_DOSES_JSON, json).apply()
  }

  fun getLowStockJson(context: Context): String =
    prefs(context).getString(KEY_LOW_STOCK_JSON, "[]").orEmpty()

  fun setLowStockJson(context: Context, json: String) {
    prefs(context).edit().putString(KEY_LOW_STOCK_JSON, json).apply()
  }

  fun wasPromptedForNotifications(context: Context): Boolean =
    prefs(context).getBoolean(KEY_PROMPTED_NOTIF, false)

  fun markPromptedForNotifications(context: Context) {
    prefs(context).edit().putBoolean(KEY_PROMPTED_NOTIF, true).apply()
  }

  fun hasSentKey(context: Context, key: String): Boolean {
    val existing = prefs(context).getStringSet(KEY_SENT_KEYS, emptySet()) ?: emptySet()
    return existing.contains(key)
  }

  fun markSentKey(context: Context, key: String) {
    val current = prefs(context).getStringSet(KEY_SENT_KEYS, emptySet()) ?: emptySet()
    val updated = HashSet<String>(current)
    updated.add(key)
    if (updated.size > 300) {
      val trimmed = updated.toList().takeLast(200).toSet()
      prefs(context).edit().putStringSet(KEY_SENT_KEYS, HashSet(trimmed)).apply()
    } else {
      prefs(context).edit().putStringSet(KEY_SENT_KEYS, updated).apply()
    }
  }

  fun getScheduledRequestCodes(context: Context): Set<Int> {
    val raw = prefs(context).getStringSet(KEY_SCHEDULED_CODES, emptySet()) ?: emptySet()
    return raw.mapNotNull { it.toIntOrNull() }.toSet()
  }

  fun setScheduledRequestCodes(context: Context, codes: Set<Int>) {
    val encoded = codes.map { it.toString() }.toSet()
    prefs(context).edit().putStringSet(KEY_SCHEDULED_CODES, HashSet(encoded)).apply()
  }

  /** Updates a single dose's cached status locally so an acted-upon notification won't re-alert offline. */
  fun updateCachedDoseStatus(context: Context, doseId: Int, status: String) {
    try {
      val arr = JSONArray(getDosesJson(context))
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        if (obj.optInt("id", -1) == doseId) {
          obj.put("status", status)
          obj.put("recorded_at", java.time.Instant.now().toString())
        }
      }
      setDosesJson(context, arr.toString())
    } catch (_: Exception) {
    }
  }

  fun isDoseConfirmedLocally(context: Context, doseId: Int): Boolean {
    return try {
      val arr = JSONArray(getDosesJson(context))
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        if (obj.optInt("id", -1) == doseId) {
          val status = obj.optString("status", "")
          val recordedAt = obj.optString("recorded_at", "")
          return status in setOf("taken", "skipped") || (recordedAt.isNotBlank() && recordedAt != "null")
        }
      }
      false
    } catch (_: Exception) {
      false
    }
  }

  fun enqueuePendingAction(context: Context, doseId: Int, status: String, note: String) {
    try {
      val arr = JSONArray(prefs(context).getString(KEY_PENDING_ACTIONS, "[]"))
      val next = JSONArray()
      for (i in 0 until arr.length()) {
        val existing = arr.optJSONObject(i) ?: continue
        if (existing.optInt("dose_id", -1) != doseId) {
          next.put(existing)
        }
      }
      val item = JSONObject()
        .put("dose_id", doseId)
        .put("status", status)
        .put("note", note)
      next.put(item)
      prefs(context).edit().putString(KEY_PENDING_ACTIONS, next.toString()).apply()
    } catch (_: Exception) {
    }
  }

  fun getPendingActions(context: Context): List<Triple<Int, String, String>> {
    val out = mutableListOf<Triple<Int, String, String>>()
    try {
      val arr = JSONArray(prefs(context).getString(KEY_PENDING_ACTIONS, "[]"))
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val id = obj.optInt("dose_id", 0)
        val status = obj.optString("status", "")
        val note = obj.optString("note", "")
        if (id > 0 && status.isNotBlank()) out.add(Triple(id, status, note))
      }
    } catch (_: Exception) {
    }
    return out
  }

  fun setPendingActions(context: Context, actions: List<Triple<Int, String, String>>) {
    val arr = JSONArray()
    actions.forEach { (id, status, note) ->
      arr.put(JSONObject().put("dose_id", id).put("status", status).put("note", note))
    }
    prefs(context).edit().putString(KEY_PENDING_ACTIONS, arr.toString()).apply()
  }

  fun clearSession(context: Context) {
    prefs(context).edit()
      .remove(KEY_AUTH_TOKEN)
      .remove(KEY_PREFS_JSON)
      .remove(KEY_DOSES_JSON)
      .remove(KEY_LOW_STOCK_JSON)
      .remove(KEY_PENDING_ACTIONS)
      .apply()
  }
}
