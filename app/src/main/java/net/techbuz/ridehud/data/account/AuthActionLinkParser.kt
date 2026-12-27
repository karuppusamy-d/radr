package net.techbuz.ridehud.data.account

import java.net.URI
import java.net.URLDecoder

enum class AuthActionMode {
    VERIFY_EMAIL,
    RESET_PASSWORD,
}

data class ParsedAuthAction(
    val mode: AuthActionMode?,
    val oobCode: String,
)

// Pure parser for Firebase email action URLs (strict origin check for external intents, flexible for manual paste).
object AuthActionLinkParser {
    private val RAW_OOB_CODE = Regex("^[A-Za-z0-9_-]{16,256}$")

    // Validates incoming ACTION_VIEW intents strictly against the configured Firebase auth host or ridehud://auth/action.
    fun parseIncomingIntentUri(rawUri: String?, allowedAuthHost: String): ParsedAuthAction? {
        val trimmed = rawUri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val normalizedHost = allowedAuthHost.trim().lowercase()
        return parseUrl(trimmed, allowedAuthHost = normalizedHost, strictOrigin = true, depth = 0)
            ?.takeIf { it.mode != null }
    }

    // Parses a URL or raw oobCode explicitly pasted by the user into the in-app verification or reset input.
    fun parse(rawInput: String?): ParsedAuthAction? {
        val trimmed = rawInput?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (!trimmed.contains("://") && !trimmed.contains("?") && !trimmed.contains("&")) {
            val code = trimmed.removePrefix("oobCode=").trim()
            return if (RAW_OOB_CODE.matches(code)) ParsedAuthAction(mode = null, oobCode = code) else null
        }
        return parseUrl(trimmed, allowedAuthHost = null, strictOrigin = false, depth = 0)
    }

    private fun parseUrl(url: String, allowedAuthHost: String?, strictOrigin: Boolean, depth: Int): ParsedAuthAction? {
        if (depth > 2) return null
        if (strictOrigin && !isAllowedOrigin(url, allowedAuthHost.orEmpty())) return null
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        val params = parseQuery(query)
        val oobCode = params["oobCode"]?.trim()?.takeIf { RAW_OOB_CODE.matches(it) }
        if (oobCode != null) {
            val mode = when (params["mode"]?.trim()) {
                "verifyEmail" -> AuthActionMode.VERIFY_EMAIL
                "resetPassword" -> AuthActionMode.RESET_PASSWORD
                else -> null
            }
            return ParsedAuthAction(mode = mode, oobCode = oobCode)
        }
        val nested = params["link"] ?: params["continueUrl"]
        if (!nested.isNullOrBlank()) {
            return parseUrl(nested, allowedAuthHost = allowedAuthHost, strictOrigin = strictOrigin, depth = depth + 1)
        }
        return null
    }

    private fun isAllowedOrigin(rawUrl: String, allowedAuthHost: String): Boolean {
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return false
        if (uri.userInfo != null || uri.port != -1) return false
        val scheme = uri.scheme?.lowercase() ?: return false
        val host = uri.host?.lowercase() ?: return false
        val path = uri.rawPath.orEmpty()
        return when (scheme) {
            "https" -> allowedAuthHost.isNotEmpty() &&
                host == allowedAuthHost &&
                (path == "/__/auth/action" || path == "/__/auth/action/")
            "ridehud" -> host == "auth" && (path == "/action" || path == "/action/")
            else -> false
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        query.split('&').forEach { pair ->
            if (pair.isEmpty()) return@forEach
            val idx = pair.indexOf('=')
            val rawKey = if (idx >= 0) pair.substring(0, idx) else pair
            val rawVal = if (idx >= 0) pair.substring(idx + 1) else ""
            val key = decode(rawKey)
            if (key.isNotEmpty()) {
                result[key] = decode(rawVal)
            }
        }
        return result
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
