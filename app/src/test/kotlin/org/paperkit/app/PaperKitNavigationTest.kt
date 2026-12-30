package org.paperkit.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.paperkit.core.common.ToolOrigin

class PaperKitNavigationTest {

    @Test
    fun `decideBackAction ignores stale double-tap from exiting route`() {
        val action = PaperKitNavigation.decideBackAction(
            currentRoute = PaperKitRoutes.SETTINGS,
            expectedRoute = PaperKitRoutes.LICENSES,
        )
        assertEquals(BackNavAction.IGNORE_STALE, action)
    }

    @Test
    fun `decideBackAction ignores stale tap when already popped to home`() {
        val action = PaperKitNavigation.decideBackAction(
            currentRoute = PaperKitRoutes.HOME,
            expectedRoute = PaperKitRoutes.PDF_EDITOR,
        )
        assertEquals(BackNavAction.IGNORE_STALE, action)
    }

    @Test
    fun `decideBackAction returns AT_HOME when home requests back without expected route`() {
        val action = PaperKitNavigation.decideBackAction(
            currentRoute = PaperKitRoutes.HOME,
            expectedRoute = null,
        )
        assertEquals(BackNavAction.AT_HOME, action)
    }

    @Test
    fun `decideBackAction allows pop when current route matches expected tool route`() {
        PaperKitNavigation.toolRoutes.forEach { route ->
            assertEquals(
                "Expected POP_OR_HOME for $route",
                BackNavAction.POP_OR_HOME,
                PaperKitNavigation.decideBackAction(currentRoute = route, expectedRoute = route),
            )
        }
    }

    @Test
    fun `decideBackAction allows pop for settings and licenses`() {
        assertEquals(
            BackNavAction.POP_OR_HOME,
            PaperKitNavigation.decideBackAction(PaperKitRoutes.SETTINGS, PaperKitRoutes.SETTINGS),
        )
        assertEquals(
            BackNavAction.POP_OR_HOME,
            PaperKitNavigation.decideBackAction(PaperKitRoutes.LICENSES, PaperKitRoutes.LICENSES),
        )
    }

    @Test
    fun `decidePostPopAction falls back to home when pop fails`() {
        assertEquals(
            PostPopAction.NAVIGATE_HOME_CLEAR_STACK,
            PaperKitNavigation.decidePostPopAction(popSucceeded = false, routeAfterPop = PaperKitRoutes.PDF_EDITOR),
        )
    }

    @Test
    fun `decidePostPopAction falls back to home when back stack becomes empty`() {
        assertEquals(
            PostPopAction.NAVIGATE_HOME_CLEAR_STACK,
            PaperKitNavigation.decidePostPopAction(popSucceeded = true, routeAfterPop = null),
        )
    }

    @Test
    fun `decidePostPopAction returns DONE when popped cleanly to home or previous screen`() {
        assertEquals(
            PostPopAction.DONE,
            PaperKitNavigation.decidePostPopAction(popSucceeded = true, routeAfterPop = PaperKitRoutes.HOME),
        )
        assertEquals(
            PostPopAction.DONE,
            PaperKitNavigation.decidePostPopAction(popSucceeded = true, routeAfterPop = PaperKitRoutes.SETTINGS),
        )
    }

    @Test
    fun `shouldConsumePayload prevents re-opening same incoming intent after returning home`() {
        val firstToken = "intent-token-1"
        assertTrue(PaperKitNavigation.shouldConsumePayload(firstToken, lastConsumedToken = null))
        assertFalse(PaperKitNavigation.shouldConsumePayload(firstToken, lastConsumedToken = firstToken))
        assertTrue(PaperKitNavigation.shouldConsumePayload("intent-token-2", lastConsumedToken = firstToken))
    }

    @Test
    fun `shouldConsumePayload rejects null or blank tokens`() {
        assertFalse(PaperKitNavigation.shouldConsumePayload(null, lastConsumedToken = null))
        assertFalse(PaperKitNavigation.shouldConsumePayload("", lastConsumedToken = null))
        assertFalse(PaperKitNavigation.shouldConsumePayload("   ", lastConsumedToken = null))
    }

    @Test
    fun `isKnownToolRoute accepts only the five tool routes`() {
        assertTrue(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.SCANNER))
        assertTrue(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.PASSPORT))
        assertTrue(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.PDF_COMPRESS))
        assertTrue(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.PDF_EDITOR))
        assertTrue(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.PHOTO_TOOLS))

        assertFalse(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.HOME))
        assertFalse(PaperKitNavigation.isKnownToolRoute(PaperKitRoutes.SETTINGS))
        assertFalse(PaperKitNavigation.isKnownToolRoute("unknown_route"))
    }

    @Test
    fun `resolveRecentTargetRoute routes PDFs to compressor or editor and images to origin tool`() {
        assertEquals(
            PaperKitRoutes.PDF_COMPRESS,
            PaperKitNavigation.resolveRecentTargetRoute(isPdf = true, toolOrigin = ToolOrigin.PDF_COMPRESS),
        )
        assertEquals(
            PaperKitRoutes.PDF_EDITOR,
            PaperKitNavigation.resolveRecentTargetRoute(isPdf = true, toolOrigin = ToolOrigin.PDF_EDITOR),
        )
        assertEquals(
            PaperKitRoutes.PDF_EDITOR,
            PaperKitNavigation.resolveRecentTargetRoute(isPdf = true, toolOrigin = ToolOrigin.SCANNER),
        )
        assertEquals(
            PaperKitRoutes.PASSPORT,
            PaperKitNavigation.resolveRecentTargetRoute(isPdf = false, toolOrigin = ToolOrigin.PASSPORT),
        )
        assertEquals(
            PaperKitRoutes.PHOTO_TOOLS,
            PaperKitNavigation.resolveRecentTargetRoute(isPdf = false, toolOrigin = ToolOrigin.PHOTO_TOOLS),
        )
    }
}
