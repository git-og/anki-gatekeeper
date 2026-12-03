package eu.isaacdempsey.ankigatekeeper

import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import java.io.File

internal val defaultMediaFolder: File
    get() = File(Environment.getExternalStorageDirectory(), "AnkiDroid/collection.media")

private fun wrapHtml(body: String, css: String, isDarkMode: Boolean): String {
    val bodyClass = if (isDarkMode) "card night_mode" else "card"
    return """<!DOCTYPE html>
<html><head>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1">
<style>
$css
img{max-width:100%;height:auto;display:block;margin:8px auto}
audio,video{max-width:100%;display:block;margin:8px auto}
body.night_mode{background-color:#1a1a1a;color:#e8e8e8}
</style>
</head><body class="$bodyClass">$body</body></html>"""
}

private const val MEDIA_HOST = "appassets.androidplatform.net"
private const val MEDIA_PATH = "/media/"

@Composable
fun CardWebView(html: String, css: String, mediaFolder: String, autoPlay: Boolean = false, modifier: Modifier = Modifier) {
    val dark = (LocalConfiguration.current.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    key(html, css, mediaFolder, autoPlay, dark) {
        var missing by remember { mutableStateOf<String?>(null) }
        Column(modifier) {
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                factory = { context ->
                    WebView(context).apply {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            settings.isAlgorithmicDarkeningAllowed = true
                        }
                        setBackgroundColor(Color.TRANSPARENT)
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true

                            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                val uri = request.url
                                if (uri.scheme != "https" || uri.authority != MEDIA_HOST) return null
                                val path = uri.path.orEmpty()
                                val name = if (path.startsWith(MEDIA_PATH)) path.removePrefix(MEDIA_PATH) else ""
                                val range = request.requestHeaders.entries.firstOrNull {
                                    it.key.equals("Range", ignoreCase = true)
                                }?.value
                                val shared = openCardMedia(File(mediaFolder), name, range)
                                val media = if (shared.status == 404) {
                                    openCardMedia(importedAudioFolder(context), name, range)
                                } else shared
                                if (media.status == 404 && name.isNotEmpty()) view.post { missing = name }
                                return WebResourceResponse(media.mime, null, media.status, media.reason, media.headers, media.body)
                            }
                        }
                        loadDataWithBaseURL(
                            "https://$MEDIA_HOST$MEDIA_PATH", wrapHtml(preprocessHtml(html, autoPlay), css, dark),
                            "text/html", "UTF-8", null,
                        )
                    }
                },
                onRelease = { it.destroy() },
            )
            missing?.let { Text("Could not read $it. Open review settings and choose Import deck audio or Media folder.") }
        }
    }
}
