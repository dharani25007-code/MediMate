package com.medimate.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

data class ApiResult(val code: Int, val body: String)

/** Minimal zero-dependency HTTP JSON client for MediMate FastAPI endpoints. */
object ApiClient {

  private fun request(
    method: String,
    urlStr: String,
    token: String,
    jsonBody: String? = null,
    connectTimeoutMs: Int = 20_000,
    readTimeoutMs: Int = 25_000,
  ): ApiResult {
    var conn: HttpURLConnection? = null
    return try {
      conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        connectTimeout = connectTimeoutMs
        readTimeout = readTimeoutMs
        setRequestProperty("Accept", "application/json")
        if (token.isNotBlank()) {
          setRequestProperty("Authorization", "Bearer $token")
        }
        if (jsonBody != null) {
          doOutput = true
          setRequestProperty("Content-Type", "application/json; charset=UTF-8")
          OutputStreamWriter(outputStream, Charsets.UTF_8).use { it.write(jsonBody) }
        }
      }
      val status = conn.responseCode
      val stream = if (status in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
      val body = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
      ApiResult(status, body)
    } catch (ex: Exception) {
      ApiResult(-1, ex.message ?: "network error")
    } finally {
      conn?.disconnect()
    }
  }

  /** Refreshes preferences, today's dashboard, and tomorrow's schedule, caching everything locally. */
  fun syncFromServer(context: Context): Boolean {
    val token = MediMateStore.getAuthToken(context)
    val baseUrl = MediMateStore.getServerUrl(context)
    if (token.isBlank()) return false

    flushPendingActions(context, baseUrl, token)

    val prefsRes = request("GET", "$baseUrl/api/notifications/preferences", token)
    if (prefsRes.code == 401) {
      MediMateStore.clearSession(context)
      return false
    }
    if (prefsRes.code in 200..299) {
      MediMateStore.setPrefsJson(context, prefsRes.body)
    }

    val dashRes = request("GET", "$baseUrl/api/dashboard", token)
    if (dashRes.code == 401) {
      MediMateStore.clearSession(context)
      return false
    }
    if (dashRes.code !in 200..299) return false

    val mergedById = LinkedHashMap<Int, JSONObject>()
    try {
      val dashJson = JSONObject(dashRes.body)
      val events = dashJson.optJSONArray("events") ?: JSONArray()
      for (i in 0 until events.length()) {
        val obj = events.optJSONObject(i) ?: continue
        val id = obj.optInt("id", 0)
        if (id > 0) mergedById[id] = obj
      }
      MediMateStore.setLowStockJson(
        context,
        (dashJson.optJSONArray("low_stock") ?: JSONArray()).toString(),
      )

      val todayStr = dashJson.optString("today", "")
      val tomorrowStr = try {
        if (todayStr.isNotBlank()) LocalDate.parse(todayStr).plusDays(1).toString()
        else LocalDate.now().plusDays(1).toString()
      } catch (_: Exception) {
        LocalDate.now().plusDays(1).toString()
      }
      val tomorrowRes = request("GET", "$baseUrl/api/doses?day=$tomorrowStr", token)
      if (tomorrowRes.code in 200..299) {
        val arr = JSONArray(tomorrowRes.body)
        for (i in 0 until arr.length()) {
          val obj = arr.optJSONObject(i) ?: continue
          val id = obj.optInt("id", 0)
          if (id > 0 && !mergedById.containsKey(id)) mergedById[id] = obj
        }
      }

      val combined = JSONArray()
      mergedById.values.forEach { combined.put(it) }
      MediMateStore.setDosesJson(context, combined.toString())
      return true
    } catch (_: Exception) {
      return false
    }
  }

  /** Fast check used right when an AlarmManager alarm fires so already-taken doses don't alert twice. */
  fun fetchDoseStillPendingOrUnknown(context: Context, doseId: Int): Boolean {
    val token = MediMateStore.getAuthToken(context)
    val baseUrl = MediMateStore.getServerUrl(context)
    if (token.isBlank()) return false
    val res = request("GET", "$baseUrl/api/doses", token, connectTimeoutMs = 4_000, readTimeoutMs = 4_000)
    if (res.code !in 200..299) return true // Offline / cold start fallback: still notify from local alarm!
    return try {
      val arr = JSONArray(res.body)
      for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        if (obj.optInt("id", 0) == doseId) {
          val status = obj.optString("status", "")
          MediMateStore.updateCachedDoseStatus(context, doseId, status)
          return status in setOf("upcoming", "overdue")
        }
      }
      true
    } catch (_: Exception) {
      true
    }
  }

  fun postDoseStatus(
    context: Context,
    doseId: Int,
    status: String,
    note: String = "Confirmed from MediMate notification",
  ): Boolean {
    val token = MediMateStore.getAuthToken(context)
    val baseUrl = MediMateStore.getServerUrl(context)
    if (token.isBlank()) return false
    val payload = JSONObject().put("status", status).put("note", note).toString()
    val res = request("POST", "$baseUrl/api/doses/$doseId/status", token, payload)
    return res.code in 200..299
  }

  private fun flushPendingActions(context: Context, baseUrl: String, token: String) {
    val pending = MediMateStore.getPendingActions(context)
    if (pending.isEmpty()) return
    val remaining = mutableListOf<Triple<Int, String, String>>()
    pending.forEach { item ->
      val (doseId, status, note) = item
      val payload = JSONObject().put("status", status).put("note", note).toString()
      val res = request("POST", "$baseUrl/api/doses/$doseId/status", token, payload)
      if (res.code !in 200..299 && res.code != 404 && res.code != 409) {
        remaining.add(item)
      }
    }
    MediMateStore.setPendingActions(context, remaining)
  }
}
