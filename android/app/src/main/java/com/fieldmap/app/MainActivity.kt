package com.fieldmap.app

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var cameraFile: File? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        web.loadUrl(HOME)
    }

    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val photo = cameraFile
        val clip = result.data?.clipData
        val many = clip?.let { c -> Array(c.itemCount) { c.getItemAt(it).uri } }
        val uri = result.data?.data
            ?: photo?.takeIf { it.length() > 0 }?.let { FileProvider.getUriForFile(this, "$packageName.files", it) }
        val picked = many ?: uri?.let { arrayOf(it) }
        fileCallback?.onReceiveValue(if (result.resultCode == RESULT_OK) picked else null)
        fileCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        val root = FrameLayout(this).apply { fitsSystemWindows = true; addView(web) }
        setContentView(root)

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
            userAgentString = "$userAgentString FieldMap/1.0"
        }

        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this))
            .build()

        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                assets.shouldInterceptRequest(request.url)

            // الروابط الخارجية تفتح في المتصفح حتى لا تصل إلى الجسر
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (request.url.host == HOST) return false
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, request.url)) }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, Uri.parse(origin).host == HOST, false)
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                cameraFile = null
                val image = params.acceptTypes.any { it.startsWith("image") }
                val pick = Intent(Intent.ACTION_GET_CONTENT)
                    .addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(if (image) "image/*" else "*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE)
                val chooser = Intent.createChooser(pick, "اختر ملفاً")
                if (image) {
                    val file = File(cacheDir, "photo_${System.currentTimeMillis()}.jpg")
                    cameraFile = file
                    val out = FileProvider.getUriForFile(this@MainActivity, "$packageName.files", file)
                    val camera = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
                        .putExtra(MediaStore.EXTRA_OUTPUT, out)
                        .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    camera.clipData = android.content.ClipData.newRawUri("photo", out)
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(camera))
                }
                return try {
                    picker.launch(chooser)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }

        web.addJavascriptInterface(Bridge(), "AndroidBridge")

        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted.add(Manifest.permission.POST_NOTIFICATIONS)
        permissions.launch(wanted.toTypedArray())
    }

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    /** الدوال التي تستدعيها صفحة الويب */
    inner class Bridge {
        @JavascriptInterface
        fun startTracking(): Boolean {
            if (ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return false
            return runCatching {
                TrackingService.trackFile(this@MainActivity).writeText("")
                ContextCompat.startForegroundService(this@MainActivity, Intent(this@MainActivity, TrackingService::class.java))
            }.isSuccess
        }

        @JavascriptInterface
        fun stopTracking() {
            stopService(Intent(this@MainActivity, TrackingService::class.java))
        }

        @JavascriptInterface
        fun getTrack(from: Int): String {
            val file = TrackingService.trackFile(this@MainActivity)
            return if (file.exists()) file.readLines().drop(from).joinToString("\n") else ""
        }

        @JavascriptInterface
        fun saveFile(base64: String, name: String, mime: String) {
            val message = runCatching {
                val image = mime.startsWith("image/")
                val type = mime.ifBlank { "application/octet-stream" }
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, type)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, (if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOWNLOADS) + "/FieldMap")
                }
                val collection = if (image) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Downloads.EXTERNAL_CONTENT_URI
                val uri = contentResolver.insert(collection, values)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(Base64.decode(base64, Base64.DEFAULT)) }
                if (image) "حفظت في الصور/FieldMap" else "حفظ في التنزيلات/FieldMap"
            }.getOrElse { "تعذر حفظ الملف" }
            runOnUiThread { Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show() }
        }
    }

    companion object {
        private const val HOST = "appassets.androidplatform.net"
        private const val HOME = "https://$HOST/assets/index.html"
    }
}
