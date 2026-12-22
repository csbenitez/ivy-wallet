package com.ivy.sharedwallet.drive

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.Test

class SharedDrivePickerPageTest {

    @Test
    fun `html includes both Shared with me and My Drive views without hiding navigation`() {
        val html = SharedDrivePickerPage.html(
            config = SharedDrivePickerConfig(apiKey = "AIzaTestKey", appId = "123456789"),
            accessToken = "ya29.token\"with'quotes",
            title = "Pick \"shared\" file",
        )

        html shouldContain ".setOwnedByMe(false)"
        html shouldContain ".setOwnedByMe(true)"
        html shouldNotContain "NAV_HIDDEN"
        html shouldContain "IvySharedPicker"
        html shouldContain "\"ya29.token\\\"with'quotes\""
        html shouldContain "\"Pick \\\"shared\\\" file\""
    }

    @Test
    fun `config isConfigured requires both apiKey and appId`() {
        SharedDrivePickerConfig("", "123").isConfigured shouldBe false
        SharedDrivePickerConfig("key", "").isConfigured shouldBe false
        SharedDrivePickerConfig("key", "123").isConfigured shouldBe true
    }
}
