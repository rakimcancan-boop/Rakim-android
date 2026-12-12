package com.vivid.e61launcher

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.KeyEvent
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var originalMenuActive = false
    private var audioFocusRequest: AudioFocusRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        setupWebView()
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun setupWebView() {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        }
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(LauncherBridge(), "AndroidLauncher")
    }

    override fun onResume() {
        super.onResume()
        originalMenuActive = false
        pushInstalledAppsToWeb()
    }

    fun pushCarStatusToWeb(json: JSONObject) {
        val safePayload = JSONObject.quote(json.toString())
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onCarStatusUpdate && window.onCarStatusUpdate($safePayload);",
                null
            )
        }
    }

    fun pushInstalledAppsToWeb() {
        val jsonArrayStr = buildInstalledAppsJson()
        val safePayload = JSONObject.quote(jsonArrayStr)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onInstalledAppsLoaded && window.onInstalledAppsLoaded($safePayload);",
                null
            )
        }
    }

    private fun buildInstalledAppsJson(): String {
        val pm = packageManager
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
        }
        val resolveInfos = pm.queryIntentActivities(mainIntent, 0)
        val array = JSONArray()

        for (info in resolveInfos) {
            val pkgName = info.activityInfo?.packageName ?: continue
            if (pkgName == packageName) continue
            val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
            if (label.isEmpty()) continue

            val obj = JSONObject().apply {
                put("name", label)
                put("pkg", pkgName)
            }
            array.put(obj)
        }
        return array.toString()
    }

    private fun launchAppByPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        return try {
            val intent = packageManager.getLaunchIntentForPackage(pkg.trim()) ?: return false
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun openYouTubeApp(): Boolean {
        return launchAppByPackage("com.google.android.youtube")
    }

    private fun requestMusicFocus(audioManager: AudioManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attrs)
                .build()
            audioFocusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
        }
    }

    private fun openOriginalCarMenuInternal() {
        val originalCandidates = listOf(
            "com.microntek.carservice",
            "com.syu.car",
            "com.car.settings",
            "com.bmw.idrive"
        )
        for (pkg in originalCandidates) {
            if (launchAppByPackage(pkg)) {
                originalMenuActive = true
                return
            }
        }

        val homeIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(homeIntent)
        originalMenuActive = true
    }

    private fun bringLauncherToFront() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            )
        }
        startActivity(intent)
        originalMenuActive = false
    }

    private fun dispatchMediaKey(audioManager: AudioManager, keyCode: Int) {
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audioManager.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    inner class LauncherBridge {

        @JavascriptInterface
        fun getInstalledApps(): String {
            return buildInstalledAppsJson()
        }

        @JavascriptInterface
        fun openPackage(pkg: String) {
            runOnUiThread {
                launchAppByPackage(pkg)
            }
        }

        @JavascriptInterface
        fun openMapsGo() {
            runOnUiThread {
                if (!launchAppByPackage("com.google.android.apps.mapslite")) {
                    launchAppByPackage("com.google.android.apps.maps")
                }
            }
        }

        @JavascriptInterface
        fun mediaControl(command: String) {
            runOnUiThread {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                when (command.trim().uppercase()) {
                    "PLAY" -> dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY)
                    "PAUSE" -> dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PAUSE)
                    "PLAY_PAUSE" -> dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                    "NEXT" -> dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_NEXT)
                    "PREV" -> dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PREVIOUS)
                    "MUTE" -> audioManager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_TOGGLE_MUTE,
                        0
                    )
                }
            }
        }

        @JavascriptInterface
        fun selectMediaSource(source: String) {
            runOnUiThread {
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                when (source.trim().uppercase()) {
                    "YOUTUBE" -> {
                        requestMusicFocus(audioManager)
                        openYouTubeApp()
                    }
                    "BLUETOOTH", "USB", "RADYO" -> {
                        requestMusicFocus(audioManager)
                    }
                }
            }
        }

        @JavascriptInterface
        fun toggleOriginalMenu() {
            runOnUiThread {
                if (originalMenuActive) {
                    bringLauncherToFront()
                } else {
                    openOriginalCarMenuInternal()
                }
            }
        }

        @JavascriptInterface
        fun openOriginalMenu() {
            runOnUiThread {
                openOriginalCarMenuInternal()
            }
        }

        @JavascriptInterface
        fun onReverseViewChanged(active: Boolean) {
            runOnUiThread {
                // Harici AV/kamera kanalını açıp kapatmak istersen burayı bağlayabilirsin
            }
        }

        @JavascriptInterface
        fun openReverseCamera() {
            runOnUiThread {
                try {
                    val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (intent.resolveActivity(packageManager) != null) {
                        startActivity(intent)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }
}
