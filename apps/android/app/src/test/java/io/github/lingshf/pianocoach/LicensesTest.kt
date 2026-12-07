package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.ui.LicenseDocs
import io.github.lingshf.pianocoach.ui.LicensesScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** AN8: the licenses shipped in the APK assets are listed and readable in the app. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class LicensesTest {
    @get:Rule val compose = createComposeRule()
    private val docs = LicenseDocs(ApplicationProvider.getApplicationContext<android.app.Application>().assets)

    @Test
    fun everyBundledLicenseIsListedWithTheSummaryFirst() {
        val names = docs.names()
        assertEquals(LicenseDocs.SUMMARY, names.first())
        for (required in listOf("verovio-COPYING.LESSER-LGPL-3.0.txt", "verovio-COPYING-GPL-3.0.txt", "Apache-2.0.txt")) {
            assertTrue("$required in $names", required in names)
        }
        assertTrue(docs.read("verovio-COPYING.LESSER-LGPL-3.0.txt").contains("GNU LESSER GENERAL PUBLIC LICENSE"))
        assertTrue(docs.read(LicenseDocs.SUMMARY).contains("libverovio.so"))
        // AN37: the piano samples' CC BY 3.0 text and the attribution with the list of changes.
        assertTrue(docs.read("SalamanderGrandPiano-CC-BY-3.0.txt").contains("Attribution 3.0 Unported"))
        val piano = docs.read("SalamanderGrandPiano-NOTICE.txt")
        for (part in listOf("Alexander Holm", "CC BY 3.0", "Changes made", "velocity layers", "pitch-shifts")) {
            assertTrue("$part in the piano notice", piano.contains(part))
        }
        assertTrue(runCatching { docs.read("../scores/twinkle.musicxml") }.isFailure)
    }

    @Test
    fun aLicenseOpensWithItsFullTextAndGoesBack() {
        var closed = false
        compose.setContent { LicensesScreen(docs, onClose = { closed = true }) }
        // About first: the app, its version and the publisher (proprietary), then the notices.
        compose.onNodeWithTag("aboutName").assertTextEquals("Piano Coach")
        compose.onNodeWithTag("aboutVersion").assertTextEquals("Version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        compose.onNodeWithTag("aboutCopyright").assertTextEquals("© 2026 lingshf. All rights reserved.")
        compose.onNodeWithText("Salamander Grand Piano V3", substring = true).assertIsDisplayed()
        val lgpl = "license:verovio-COPYING.LESSER-LGPL-3.0.txt"
        compose.waitUntil(5_000) {
            compose
                .onAllNodes(
                    androidx.compose.ui.test
                        .hasTestTag("license:${LicenseDocs.SUMMARY}"),
                ).fetchSemanticsNodes()
                .isNotEmpty()
        }
        compose.onNodeWithTag("licenseList").performScrollToNode(
            androidx.compose.ui.test
                .hasTestTag(lgpl),
        )
        compose.onNodeWithTag(lgpl).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithTagText("GNU LESSER GENERAL PUBLIC LICENSE")
        }
        compose.onNodeWithText("Back").performClick()
        compose.onNodeWithTag("license:${LicenseDocs.SUMMARY}").assertIsDisplayed()
        compose.onNodeWithText("Close").performClick()
        assertTrue(closed)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagText(text: String): Boolean =
        onAllNodes(
            androidx.compose.ui.test
                .hasTestTag("licenseText") and
                androidx.compose.ui.test
                    .hasText(text, substring = true),
            useUnmergedTree = true,
        ).fetchSemanticsNodes().isNotEmpty()
}
