package com.easydownit.app

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private lateinit var web: WebView
    private lateinit var bar: ProgressBar
    private lateinit var splash: View
    private lateinit var splashLogo: View
    private lateinit var splashStatus: TextView
    private lateinit var errorBox: View
    private lateinit var errorText: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var pulse: ObjectAnimator? = null
    private var splashHidden = false
    private var loadFailed = false
    private var ticks = 0

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        web = findViewById(R.id.web)
        bar = findViewById(R.id.bar)
        splash = findViewById(R.id.splash)
        splashLogo = findViewById(R.id.splashLogo)
        splashStatus = findViewById(R.id.splashStatus)
        errorBox = findViewById(R.id.errorBox)
        errorText = findViewById(R.id.errorText)

        findViewById<Button>(R.id.retry).setOnClickListener { startEngine(null) }

        pulse = ObjectAnimator.ofFloat(splashLogo, "alpha", 1f, 0.35f).apply {
            duration = 700
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            start()
        }

        setupWebView()
        askPermissions()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (web.canGoBack()) {
                    web.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        startEngine(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (ServerService.state == "ready") loadSite(intent) else startEngine(intent)
    }

    // ------------------------------------------------------------ permissions

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (need.isNotEmpty()) permLauncher.launch(need.toTypedArray())
    }

    // ------------------------------------------------------------ engine + load

    /** Background service start karo, ready hote hi website load karo. */
    private fun startEngine(from: Intent?) {
        handler.removeCallbacksAndMessages(null)
        errorBox.visibility = View.GONE
        loadFailed = false
        ticks = 0
        splashStatus.text = "> booting engine_"
        if (splashHidden) {
            splashHidden = false
            splash.alpha = 1f
            splash.visibility = View.VISIBLE
            pulse?.start()
        }

        ContextCompat.startForegroundService(this, Intent(this, ServerService::class.java))

        val tick = object : Runnable {
            override fun run() {
                when (ServerService.state) {
                    "ready" -> loadSite(from)
                    "error" -> showError(ServerService.error ?: "Engine start nahi hua")
                    else -> {
                        ticks++
                        if (ticks == 12) splashStatus.text = "> pehli baar engine unpack ho raha hai (10-30 sec)_"
                        if (ticks == 150) splashStatus.text = "> thoda aur time lag raha hai..._"
                        handler.postDelayed(this, 200)
                    }
                }
            }
        }
        handler.post(tick)
    }

    private fun sharedLink(from: Intent?): String? {
        if (from?.action != Intent.ACTION_SEND) return null
        val text = from.getStringExtra(Intent.EXTRA_TEXT) ?: return null
        return Regex("https?://\\S+").find(text)?.value
    }

    private fun loadSite(from: Intent?) {
        loadFailed = false
        errorBox.visibility = View.GONE
        val base = "http://127.0.0.1:${ServerService.port}"
        val shared = sharedLink(from)
        web.loadUrl(if (shared != null) "$base/?url=${Uri.encode(shared)}" else base)
    }

    private fun showError(msg: String) {
        loadFailed = true
        bar.visibility = View.GONE
        errorText.text = msg
        errorBox.visibility = View.VISIBLE
        hideSplash()
    }

    private fun hideSplash() {
        if (splashHidden) return
        splashHidden = true
        pulse?.cancel()
        splash.animate().alpha(0f).setDuration(450).withEndAction { splash.visibility = View.GONE }.start()
    }

    // ------------------------------------------------------------ WebView

    private fun toast(msg: String) {
        runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    private fun saveJob(id: String) {
        thread {
            try {
                val where = Saver.save(applicationContext, Engine.jobs[id])
                toast("✔ Saved: $where")
            } catch (e: Exception) {
                toast("Save fail: " + Engine.cleanErr(e))
            }
        }
    }

    /** Website ke JavaScript se call hone wale functions (window.EasyNative). */
    inner class Bridge {
        @JavascriptInterface
        fun isEmbedded(): Boolean = true

        @JavascriptInterface
        fun saveJob(id: String) = this@MainActivity.saveJob(id)

        @JavascriptInterface
        fun updateYtdlp() {
            thread {
                toast("yt-dlp update ho raha hai...")
                toast(Engine.updateYtdlp())
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.setSupportZoom(false)
        s.builtInZoomControls = false
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        s.userAgentString = s.userAgentString + " EasyDownItApp/1.0"

        web.setBackgroundColor(0xFF05050A.toInt())
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.addJavascriptInterface(Bridge(), "EasyNative")

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                bar.progress = 0
                bar.visibility = View.VISIBLE
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                bar.visibility = View.GONE
                if (!loadFailed) {
                    errorBox.visibility = View.GONE
                    hideSplash()
                }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    showError("Engine se connect nahi hua.\n${error?.description ?: ""}\n\nRETRY dabao.")
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                if (uri.host == "127.0.0.1" || uri.scheme == "about" || uri.scheme == "blob" || uri.scheme == "data") {
                    return false
                }
                try {
                    startActivity(Intent(Intent.ACTION_VIEW, uri))
                } catch (ignored: Exception) {
                }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                bar.progress = newProgress
            }
        }

        // Agar page kisi link se file download karwaye to wahi local save use ho
        web.setDownloadListener { url, _, _, _, _ ->
            val id = url.substringAfter("/api/file/", "").substringBefore("?")
            if (id.isNotEmpty()) saveJob(id)
        }
    }

    override fun onResume() {
        super.onResume()
        web.onResume()
    }

    override fun onPause() {
        web.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        pulse?.cancel()
        web.destroy()
        super.onDestroy()
    }
}
