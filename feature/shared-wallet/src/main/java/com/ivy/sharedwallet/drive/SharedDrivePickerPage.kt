package com.ivy.sharedwallet.drive

import com.ivy.sharedwallet.BuildConfig
import kotlinx.serialization.json.JsonPrimitive
import javax.inject.Inject

/**
 * Google Picker configuration for choosing shared ledger files with the `drive.file` scope.
 * Uses a plain class to satisfy Ivy's Detekt rules.
 */
class SharedDrivePickerConfig(
    val apiKey: String,
    val appId: String,
) {
    val isConfigured: Boolean get() = apiKey.isNotBlank() && appId.isNotBlank()
}

class SharedDrivePickerConfigProvider @Inject constructor() {
    fun config(): SharedDrivePickerConfig = SharedDrivePickerConfig(
        apiKey = BuildConfig.GOOGLE_PICKER_API_KEY,
        appId = BuildConfig.GOOGLE_CLOUD_PROJECT_NUMBER,
    )
}

/**
 * Web page hosting Google Picker inside a WebView.
 *
 * Exposes both "Shared with me" (`setOwnedByMe(false)`) and "My Drive" (`setOwnedByMe(true)`)
 * tabs with navigation visible so collaborators can easily pick a shared `.ivyshared.json` file.
 */
object SharedDrivePickerPage {
    const val JS_INTERFACE = "IvySharedPicker"
    const val BASE_URL = "https://ivy-wallet.local/"

    fun html(config: SharedDrivePickerConfig, accessToken: String, title: String): String {
        fun js(value: String): String = JsonPrimitive(value).toString()
        return """
<!DOCTYPE html>
<html>
<head>
<meta name="viewport" content="width=device-width, initial-scale=1">
<style>html, body { margin: 0; height: 100%; background: #fff; }</style>
<script>
function fail(message) { $JS_INTERFACE.onError(String(message)); }
function start() {
  if (typeof gapi === 'undefined') { fail('Google API script did not load'); return; }
  gapi.load('picker', { callback: build, onerror: function () { fail('Picker did not load'); } });
}
function build() {
  try {
    var sharedView = new google.picker.DocsView(google.picker.ViewId.DOCS)
      .setOwnedByMe(false)
      .setIncludeFolders(true)
      .setMode(google.picker.DocsViewMode.LIST);
    var myDriveView = new google.picker.DocsView(google.picker.ViewId.DOCS)
      .setOwnedByMe(true)
      .setIncludeFolders(true)
      .setMode(google.picker.DocsViewMode.LIST);
    var picker = new google.picker.PickerBuilder()
      .setOAuthToken(${js(accessToken)})
      .setDeveloperKey(${js(config.apiKey)})
      .setAppId(${js(config.appId)})
      .setTitle(${js(title)})
      .addView(sharedView)
      .addView(myDriveView)
      .setSize(window.innerWidth, window.innerHeight)
      .setCallback(onPicked)
      .build();
    picker.setVisible(true);
  } catch (e) { fail(e); }
}
function onPicked(data) {
  var action = data[google.picker.Response.ACTION];
  if (action === google.picker.Action.PICKED) {
    var doc = data[google.picker.Response.DOCUMENTS][0];
    $JS_INTERFACE.onPicked(doc[google.picker.Document.ID], doc[google.picker.Document.NAME] || '');
  } else if (action === google.picker.Action.CANCEL) {
    $JS_INTERFACE.onCancel();
  }
}
</script>
<script src="https://apis.google.com/js/api.js" onload="start()" onerror="fail('Network error')"></script>
</head>
<body></body>
</html>
""".trimIndent()
    }
}
