package app.loft.android.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UiTreeFilterTest {
    private fun raw(
        id: String,
        pkg: String = "com.example.app",
        text: String = "",
        clickable: Boolean = true,
        isPassword: Boolean = false,
        isSensitive: Boolean = false,
    ) = RawUiNode(
        id = id,
        packageName = pkg,
        className = "android.widget.Button",
        text = text,
        contentDescription = "",
        viewId = id,
        leftPx = 100,
        topPx = 200,
        rightPx = 500,
        bottomPx = 400,
        clickable = clickable,
        editable = false,
        scrollable = false,
        isPassword = isPassword,
        isSensitive = isSensitive,
        visibleToUser = true,
    )

    @Test
    fun dropsSelfPackageSensitiveNodesAndNormalizesCoordinates() {
        val nodes = UiTreeFilter.filterAndNormalize(
            rawNodes = listOf(
                raw("loft_bar", pkg = UiTreeFilter.SELF_PACKAGE, text = "Loft"),
                raw("pin_field", text = "1234", isPassword = true),
                raw("bank_balance", text = "€900", isSensitive = true),
                raw("submit", text = "Zoeken"),
            ),
            screenWidthPx = 1000,
            screenHeightPx = 2000,
        )
        assertEquals(1, nodes.size)
        assertEquals("submit", nodes[0].id)
        assertEquals(NormalizedBounds(100, 100, 500, 200), nodes[0].bounds)
    }

    @Test
    fun returnsEmptyWhenWindowIsSecure() {
        val nodes = UiTreeFilter.filterAndNormalize(
            rawNodes = listOf(raw("submit", text = "OK")),
            screenWidthPx = 1000,
            screenHeightPx = 2000,
            isSecureWindow = true,
        )
        assertEquals(0, nodes.size)
    }

    @Test
    fun findUniqueMatchRejectsAmbiguousMatches() {
        val nodes = UiTreeFilter.filterAndNormalize(
            rawNodes = listOf(
                raw("send_1", text = "Verstuur"),
                raw("send_2", text = "Verstuur"),
                raw("settings", text = "Instellingen"),
            ),
            screenWidthPx = 1000,
            screenHeightPx = 2000,
        )
        assertNull(UiTreeFilter.findUniqueMatch(nodes, "Verstuur"))
        assertEquals("settings", UiTreeFilter.findUniqueMatch(nodes, "instellingen")?.id)
    }

    @Test
    fun touchExecutorMapsNormalizedCoordinatesWithinScreenBounds() {
        assertEquals(0f, TouchExecutor.toScreenPixels(0, 1440), 0.01f)
        assertEquals(1439f, TouchExecutor.toScreenPixels(1000, 1440), 0.01f)
        assertEquals(1439f, TouchExecutor.toScreenPixels(1200, 1440), 0.01f)
    }
}
