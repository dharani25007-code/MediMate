package com.medimate.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** Standalone MediMate Android host wrapping the live web app with native exact-alarm notifications. */
class MainActivity : AppCompatActivity() {

  private lateinit var webView: WebView
  private lateinit var progressBar: ProgressBar
  private lateinit var splashOverlay: LinearLayout
  private lateinit var errorOverlay: LinearLayout
  private lateinit var errorDetail: TextView

  private var filePathCallback: ValueCallback<Array<Uri>>? = null
  private var hasFinishedFirstLoad = false
  private var lastResumeSyncAtMs = 0L

  private val notifPermissionLauncher =
    registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
      if (granted) {
        NotificationHelper.ensureChannels(this)
        SyncScheduler.enqueueImmediateSync(this)
      }
    }

  private val fileChooserLauncher =
    registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val cb = filePathCallback ?: return@registerForActivityResult
      filePathCallback = null
      val data = result.data
      val uris = WebChromeClient.FileChooserParams.parseResult(result.resultCode, data)
      cb.onReceiveValue(uris)
    }

  private val doseUpdatedReceiver = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
      runOnUiThread {
        webView.evaluateJavascript(
          "window.dispatchEvent(new CustomEvent('medimate-dose-updated'));",
          null,
        )
      }
    }
  }

  @SuppressLint("SetJavaScriptEnabled")
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    setContentView(R.layout.activity_main)

    webView = findViewById(R.id.webview)
    progressBar = findViewById(R.id.progress_bar)
    splashOverlay = findViewById(R.id.splash_overlay)
    errorOverlay = findViewById(R.id.error_overlay)
    errorDetail = findViewById(R.id.error_detail)

    NotificationHelper.ensureChannels(this)

    findViewById<Button>(R.id.btn_retry).setOnClickListener {
      loadMediMate()
    }
    findViewById<Button>(R.id.btn_server_url).setOnClickListener {
      promptServerUrl()
    }

    configureWebView()
    setupBackHandling()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      !MediMateStore.wasPromptedForNotifications(this) &&
      ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) {
      MediMateStore.markPromptedForNotifications(this)
      notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    if (MediMateStore.getAuthToken(this).isNotBlank()) {
      SyncScheduler.ensurePeriodicSync(this)
      SyncScheduler.enqueueImmediateSync(this)
    }

    val initialPath = intent?.getStringExtra("target_path")
    loadMediMate(initialPath)
  }

  override fun onStart() {
    super.onStart()
    val filter = IntentFilter(DoseActionReceiver.ACTION_DOSE_UPDATED)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      registerReceiver(doseUpdatedReceiver, filter, RECEIVER_NOT_EXPORTED)
    } else {
      @Suppress("DEPRECATION")
      registerReceiver(doseUpdatedReceiver, filter)
    }
  }

  override fun onStop() {
    try {
      unregisterReceiver(doseUpdatedReceiver)
    } catch (_: Exception) {
    }
    super.onStop()
  }

  override fun onResume() {
    super.onResume()
    val now = System.currentTimeMillis()
    if (MediMateStore.getAuthToken(this).isNotBlank() && now - lastResumeSyncAtMs > 10_000L) {
      lastResumeSyncAtMs = now
      SyncScheduler.enqueueImmediateSync(this)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    val path = intent.getStringExtra("target_path") ?: return
    navigateToAppPath(path)
  }

  @SuppressLint("SetJavaScriptEnabled")
  private fun configureWebView() {
    CookieManager.getInstance().apply {
      setAcceptCookie(true)
      setAcceptThirdPartyCookies(webView, true)
    }
    webView.settings.apply {
      javaScriptEnabled = true
      domStorageEnabled = true
      allowFileAccess = true
      allowContentAccess = true
      mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
      userAgentString = "$userAgentString MediMateAndroid/1.0"
    }
    webView.addJavascriptInterface(AndroidBridge(), "MediMateAndroid")

    webView.webChromeClient = object : WebChromeClient() {
      override fun onProgressChanged(view: WebView?, newProgress: Int) {
        progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
        progressBar.progress = newProgress
      }

      override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?,
      ): Boolean {
        this@MainActivity.filePathCallback?.onReceiveValue(null)
        this@MainActivity.filePathCallback = filePathCallback
        return try {
          val chooser = fileChooserParams?.createIntent()
            ?: Intent(Intent.ACTION_GET_CONTENT).apply {
              addCategory(Intent.CATEGORY_OPENABLE)
              type = "*/*"
              putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf"))
            }
          fileChooserLauncher.launch(Intent.createChooser(chooser, "Select prescription file"))
          true
        } catch (_: Exception) {
          this@MainActivity.filePathCallback?.onReceiveValue(null)
          this@MainActivity.filePathCallback = null
          false
        }
      }
    }

    webView.webViewClient = object : WebViewClient() {
      override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val url = request?.url ?: return false
        val urlStr = url.toString()
        val serverHost = Uri.parse(MediMateStore.getServerUrl(this@MainActivity)).host
        if (urlStr.endsWith(".apk", ignoreCase = true) || url.host != serverHost) {
          startActivity(Intent(Intent.ACTION_VIEW, url))
          return true
        }
        return false
      }

      override fun onPageFinished(view: WebView?, url: String?) {
        super.onPageFinished(view, url)
        hasFinishedFirstLoad = true
        splashOverlay.visibility = View.GONE
        CookieManager.getInstance().flush()
      }

      override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?,
      ) {
        super.onReceivedError(view, request, error)
        if (request?.isForMainFrame == true) {
          splashOverlay.visibility = View.GONE
          errorOverlay.visibility = View.VISIBLE
          val reason = error?.description?.toString() ?: "Connection timed out"
          errorDetail.text = "Server (${MediMateStore.getServerUrl(this@MainActivity)}): $reason"
        }
      }
    }
  }

  private fun setupBackHandling() {
    onBackPressedDispatcher.addCallback(
      this,
      object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
          if (webView.canGoBack()) {
            webView.goBack()
          } else {
            isEnabled = false
            onBackPressedDispatcher.onBackPressed()
          }
        }
      },
    )
  }

  private fun loadMediMate(targetPath: String? = null) {
    errorOverlay.visibility = View.GONE
    if (!hasFinishedFirstLoad) {
      splashOverlay.visibility = View.VISIBLE
    }
    val base = MediMateStore.getServerUrl(this)
    val cleanPath = targetPath?.takeIf { it.startsWith("/") } ?: ""
    webView.loadUrl("$base$cleanPath")
  }

  private fun navigateToAppPath(path: String) {
    val clean = path.takeIf { it.startsWith("/") } ?: "/"
    if (hasFinishedFirstLoad) {
      webView.evaluateJavascript(
        "if(window.location.pathname!=='$clean'){window.history.pushState({},'','$clean');window.dispatchEvent(new PopStateEvent('popstate'));}",
        null,
      )
    } else {
      loadMediMate(clean)
    }
  }

  private fun promptServerUrl() {
    val input = EditText(this).apply {
      inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
      setText(MediMateStore.getServerUrl(this@MainActivity))
    }
    AlertDialog.Builder(this)
      .setTitle("MediMate server URL")
      .setMessage("Default: https://medimate-8w61.onrender.com")
      .setView(input)
      .setPositiveButton("Save") { _, _ ->
        val next = input.text?.toString()?.trim().orEmpty()
        if (next.startsWith("http://") || next.startsWith("https://")) {
          MediMateStore.setServerUrl(this, next)
          hasFinishedFirstLoad = false
          loadMediMate()
        } else {
          Toast.makeText(this, "Enter a valid http:// or https:// URL", Toast.LENGTH_SHORT).show()
        }
      }
      .setNegativeButton("Cancel", null)
      .show()
  }

  inner class AndroidBridge {
    @JavascriptInterface
    fun syncAuth(token: String, baseUrl: String) {
      if (baseUrl.startsWith("http://") || baseUrl.startsWith("https://")) {
        MediMateStore.setServerUrl(this@MainActivity, baseUrl)
      }
      if (token.isNotBlank()) {
        MediMateStore.setAuthToken(this@MainActivity, token)
        SyncScheduler.ensurePeriodicSync(this@MainActivity)
        SyncScheduler.enqueueImmediateSync(this@MainActivity)
      }
    }

    @JavascriptInterface
    fun syncNow() {
      SyncScheduler.enqueueImmediateSync(this@MainActivity)
    }

    @JavascriptInterface
    fun syncSnapshot(prefsJson: String, dosesJson: String) {
      if (prefsJson.isNotBlank() && prefsJson != "undefined" && prefsJson != "null") {
        MediMateStore.setPrefsJson(this@MainActivity, prefsJson)
      }
      if (dosesJson.isNotBlank() && dosesJson != "undefined" && dosesJson != "null") {
        MediMateStore.setDosesJson(this@MainActivity, dosesJson)
      }
      AlarmScheduler.evaluateAndSchedule(this@MainActivity, fireImmediateMissedDuringSync = false)
    }

    @JavascriptInterface
    fun hasExactAlarmPermission(): Boolean = AlarmScheduler.canScheduleExact(this@MainActivity)

    @JavascriptInterface
    fun openExactAlarmSettings() {
      runOnUiThread {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !AlarmScheduler.canScheduleExact(this@MainActivity)) {
          val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
            data = Uri.parse("package:$packageName")
          }
          startActivity(intent)
        }
      }
    }

    @JavascriptInterface
    fun clearAuth() {
      MediMateStore.clearSession(this@MainActivity)
      SyncScheduler.cancelAll(this@MainActivity)
    }

    @JavascriptInterface
    fun sendTestNotification() {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
      ) {
        runOnUiThread { notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        return
      }
      NotificationHelper.showTestNotification(this@MainActivity)
    }

    @JavascriptInterface
    fun requestNotificationAccess() {
      runOnUiThread {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
          ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
          notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
          Toast.makeText(this@MainActivity, "MediMate notifications are enabled on this device.", Toast.LENGTH_SHORT).show()
        }
      }
    }
  }
}
