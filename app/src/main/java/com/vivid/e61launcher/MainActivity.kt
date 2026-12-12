package com.vivid.e61launcher

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Environment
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
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var originalMenuActive = false
    private var audioFocusRequest: AudioFocusRequest? = null
    private var mediaPlayer: MediaPlayer? = null

    private val audioExtensions = setOf("mp3", "wav", "ogg", "m4a", "flac", "aac", "wma")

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
        pushUsbTracksToWeb()
    }

    override fun onDestroy() {
        releaseMediaPlayer()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) {
            webView.goBack()
            return
        }
        webView.evaluateJavascript(
            "window.onLauncherBackPressed && window.onLauncherBackPressed();",
            null
        )
    }

    private fun releaseMediaPlayer() {
        try {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        } catch (_: Exception) {
        } finally {
            mediaPlayer = null
        }
    }

    private fun playAudioFile(filePath: String) {
        val file = File(filePath)
        if (!file.exists() || !file.canRead()) return

        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        requestMusicFocus(audioManager)

        releaseMediaPlayer()
        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnPreparedListener { mp -> mp.start() }
                setOnCompletionListener {
                    webView.post {
                        webView.evaluateJavascript(
                            "window.onUsbTrackEnded && window.onUsbTrackEnded();",
                            null
                        )
                    }
                }
                prepareAsync()
            }
        } catch (_: Exception) {
        }
    }

    private fun scanAudioFiles(dir: File, outArray: JSONArray, maxCount: Int = 500) {
        if (!dir.exists() || !dir.isDirectory || outArray.length() >= maxCount) return
        val children = dir.listFiles() ?: return

        for (item in children) {
            if (outArray.length() >= maxCount) break
            if (item.isDirectory) {
                val nameLower = item.name.lowercase()
                if (nameLower == "android" || nameLower.startsWith(".")) continue
                scanAudioFiles(item, outArray, maxCount)
            } else if (item.isFile) {
                val ext = item.extension.lowercase()
                if (ext in audioExtensions) {
                    val title = item.nameWithoutExtension
                    val obj = JSONObject().apply {
                        put("title", title)
                        put("fileName", item.name)
                        put("path", item.absolutePath)
                        put("folder", item.parentFile?.name ?: "USB")
                    }
                    outArray.put(obj)
                }
            }
        }
    }

    private fun buildUsbTracksJson(): String {
        val result = JSONArray()
        val roots = mutableListOf<File>()

        @Suppress("DEPRECATION")
        val primaryStorage = Environment.getExternalStorageDirectory()
        if (primaryStorage != null) {
            roots.add(primaryStorage)
        }

        val storageDir = File("/storage")
        if (storageDir.exists() && storageDir.isDirectory) {
            storageDir.listFiles()?.forEach { entry ->
                if (entry.isDirectory &&
                    entry.name != "emulated" &&
                    entry.name != "self" &&
                    !entry.name.startsWith(".")
                ) {
                    roots.add(entry)
                }
            }
        }

        val mntDir = File("/mnt")
        if (mntDir.exists() && mntDir.isDirectory) {
            mntDir.listFiles()?.forEach { entry ->
                if (entry.isDirectory &&
                    (entry.name.contains("usb", ignoreCase = true) ||
                        entry.name.contains("udisk", ignoreCase = true) ||
                        entry.name.contains("media", ignoreCase = true))
                ) {
                    roots.add(entry)
                }
            }
        }

        val uniqueRoots = roots.mapNotNull {
            try { it.canonicalFile } catch (_: Exception) { null }
        }.distinct()

        for (root in uniqueRoots) {
            scanAudioFiles(root, result)
        }
        return result.toString()
    }

    fun pushUsbTracksToWeb() {
        val jsonStr = buildUsbTracksJson()
        val safePayload = JSONObject.quote(jsonStr)
        runOnUiThread {
            webView.evaluateJavascript(
                "window.onUsbTracksLoaded && window.onUsbTracksLoaded($safePayload);",
                null
            )
        }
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

    private fun openRadioApp(): Boolean {
        val radioCandidates = listOf(
            "com.android.fmradio",
            "com.microntek.radio",
            "com.syu.radio",
            "com.fyt.radio"
        )
        for (pkg in radioCandidates) {
            if (launchAppByPackage(pkg)) {
                return true
            }
        }
        return false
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
        fun getUsbTracks(): String {
            return buildUsbTracksJson()
        }

        @JavascriptInterface
        fun playUsbTrack(filePath: String) {
            runOnUiThread {
                playAudioFile(filePath)
            }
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
                    "PLAY" -> {
                        if (mediaPlayer != null && !mediaPlayer!!.isPlaying) {
                            mediaPlayer?.start()
                        } else {
                            dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY)
                        }
                    }
                    "PAUSE" -> {
                        if (mediaPlayer != null && mediaPlayer!!.isPlaying) {
                            mediaPlayer?.pause()
                        } else {
                            dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PAUSE)
                        }
                    }
                    "PLAY_PAUSE" -> {
                        if (mediaPlayer != null) {
                            if (mediaPlayer!!.isPlaying) mediaPlayer?.pause() else mediaPlayer?.start()
                        } else {
                            dispatchMediaKey(audioManager, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                        }
                    }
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
                    "RADYO" -> {
                        requestMusicFocus(audioManager)
                        openRadioApp()
                    }
                    "USB" -> {
                        requestMusicFocus(audioManager)
                        pushUsbTracksToWeb()
                    }
                    "BLUETOOTH" -> {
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
