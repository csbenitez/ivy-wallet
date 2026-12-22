package com.ivy.sharedwallet.drive

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Full-screen WebView dialog displaying Google Picker so the user can pick a shared
 * workspace file and grant `drive.file` access to it.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SharedDrivePickerDialog(
    html: String,
    onPick: (id: String, name: String) -> Unit,
    onCancel: () -> Unit,
    onError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val picked = rememberUpdatedState(onPick)
    val cancel = rememberUpdatedState(onCancel)
    val error = rememberUpdatedState(onError)
    Dialog(
        onDismissRequest = onCancel,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        AndroidView(
            modifier = modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    val webView = this
                    addJavascriptInterface(
                        object {
                            @JavascriptInterface
                            fun onPicked(id: String, name: String) {
                                webView.post { picked.value(id, name) }
                            }

                            @JavascriptInterface
                            fun onCancel() {
                                webView.post { cancel.value() }
                            }

                            @JavascriptInterface
                            fun onError(message: String) {
                                webView.post { error.value(message) }
                            }
                        },
                        SharedDrivePickerPage.JS_INTERFACE,
                    )
                    loadDataWithBaseURL(
                        SharedDrivePickerPage.BASE_URL,
                        html,
                        "text/html",
                        "utf-8",
                        null,
                    )
                }
            },
            onRelease = { it.destroy() },
        )
    }
}
