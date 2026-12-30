package org.paperkit.app

import org.paperkit.core.common.ToolOrigin

/**
 * Pure-Kotlin navigation decision returned before attempting to pop the back stack.
 */
enum class BackNavAction {
    /** Ignore a stale back press (for example, rapid double-tap on an exiting screen). */
    IGNORE_STALE,

    /** Already at Home; let the system handle Back naturally (exit the app). */
    AT_HOME,

    /** Safe to pop the current destination, falling back to Home if popping fails. */
    POP_OR_HOME,
}

/**
 * Pure-Kotlin navigation decision evaluated immediately after `popBackStack()`.
 */
enum class PostPopAction {
    /** Back stack popped cleanly to a valid destination. */
    DONE,

    /** Pop failed or left an empty stack; navigate to Home clearing the stack. */
    NAVIGATE_HOME_CLEAR_STACK,
}

/**
 * Pure-Kotlin helpers for back-navigation, incoming payload deduplication,
 * and route resolution in `:app` (directly unit-testable on the JVM).
 */
object PaperKitNavigation {
    val toolRoutes: Set<String> = setOf(
        PaperKitRoutes.SCANNER,
        PaperKitRoutes.PASSPORT,
        PaperKitRoutes.PDF_COMPRESS,
        PaperKitRoutes.PDF_EDITOR,
        PaperKitRoutes.PHOTO_TOOLS,
    )

    fun isKnownToolRoute(route: String): Boolean = route in toolRoutes

    /**
     * Decides how to handle a back-navigation request originating from [expectedRoute]
     * while the NavController is currently displaying [currentRoute].
     */
    fun decideBackAction(
        currentRoute: String?,
        expectedRoute: String?,
    ): BackNavAction {
        if (expectedRoute != null && currentRoute != null && currentRoute != expectedRoute) {
            return BackNavAction.IGNORE_STALE
        }
        if (currentRoute == PaperKitRoutes.HOME) {
            return BackNavAction.AT_HOME
        }
        return BackNavAction.POP_OR_HOME
    }

    /**
     * Decides what to do after invoking `navController.popBackStack()`.
     * Prevents users from ever getting stuck on a non-Home screen when the back stack
     * is empty (e.g., unusual deep-link or state-restoration entry).
     */
    fun decidePostPopAction(
        popSucceeded: Boolean,
        routeAfterPop: String?,
    ): PostPopAction {
        return if (!popSucceeded || routeAfterPop == null) {
            PostPopAction.NAVIGATE_HOME_CLEAR_STACK
        } else {
            PostPopAction.DONE
        }
    }

    /**
     * Returns true only when [payloadToken] is non-blank and has not already been consumed.
     */
    fun shouldConsumePayload(
        payloadToken: String?,
        lastConsumedToken: String?,
    ): Boolean {
        if (payloadToken.isNullOrBlank()) return false
        return payloadToken != lastConsumedToken
    }

    /**
     * Resolves which tool route should open a recent file entry.
     */
    fun resolveRecentTargetRoute(
        isPdf: Boolean,
        toolOrigin: ToolOrigin,
    ): String {
        return if (isPdf) {
            if (toolOrigin == ToolOrigin.PDF_COMPRESS) {
                PaperKitRoutes.PDF_COMPRESS
            } else {
                PaperKitRoutes.PDF_EDITOR
            }
        } else {
            toolOrigin.route
        }
    }
}
