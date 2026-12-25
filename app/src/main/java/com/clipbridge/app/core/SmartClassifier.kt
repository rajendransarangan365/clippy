package com.clipbridge.app.core

enum class ContentType {
    PHONE,
    EMAIL,
    URL,
    OTP,
    UPI,
    BANK_ACCOUNT,
    WIFI_PASSWORD,
    TRACKING,
    CODE,
    JSON,
    TEXT,
}

enum class Sensitivity {
    NORMAL,
    SENSITIVE,
    RESTRICTED,
}

data class ClassificationResult(
    val contentType: ContentType,
    val sensitivity: Sensitivity,
)

/**
 * Pure Kotlin metadata-only clipboard content classifier (S31–S40, S80–S82).
 * Never executes commands, dials numbers, opens links, or initiates payments.
 */
object SmartClassifier {

    private val EMAIL_REGEX = Regex("^[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}$")
    private val URL_REGEX = Regex("^https?://\\S+$", RegexOption.IGNORE_CASE)
    private val UPI_REGEX = Regex("^[a-zA-Z0-9.\\-_]{2,256}@[a-zA-Z]{2,64}$")
    private val OTP_PURE_REGEX = Regex("^\\d{4,8}$")
    private val OTP_CONTEXT_REGEX = Regex("\\b(otp|one[\\s\\-]?time|verification|passcode|pin|code)\\b", RegexOption.IGNORE_CASE)
    private val WIFI_REGEX = Regex("(wifi|wi-fi|wpa2?|ssid|psk|password)\\s*[:=]", RegexOption.IGNORE_CASE)
    private val BANK_CONTEXT_REGEX = Regex("\\b(ifsc|iban|swift|routing|account\\s*(no|number|#)|a/c|bank)\\b", RegexOption.IGNORE_CASE)
    private val IFSC_REGEX = Regex("\\b[A-Z]{4}0[A-Z0-9]{6}\\b")
    private val TRACKING_REGEX = Regex("^(1Z[0-9A-Z]{16}|[A-Z]{2}\\d{9}[A-Z]{2}|\\d{12,22})$")
    private val CODE_KEYWORD_REGEX = Regex("\\b(fun |class |def |function |const |let |var |import |package |return |public |private |SELECT |FROM |WHERE )\\b")
    private val PHONE_CHARS_REGEX = Regex("^[+0-9*#()\\-\\s.]+$")

    private val KNOWN_EMAIL_TLDS = setOf(
        "com", "net", "org", "in", "io", "co", "gov", "edu", "me", "dev", "app", "uk", "us", "de", "jp", "ai", "info",
    )

    fun normalizePhoneNumber(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus) "+$digits" else digits
    }

    fun looksLikePhoneNumber(raw: String): Boolean {
        val t = raw.trim()
        if (t.isEmpty() || !PHONE_CHARS_REGEX.matches(t)) return false
        val digits = t.count { it.isDigit() }
        return digits in 7..15
    }

    fun looksLikeEmail(raw: String): Boolean {
        val t = raw.trim()
        if (!EMAIL_REGEX.matches(t)) return false
        val domain = t.substringAfter('@').lowercase()
        val tld = domain.substringAfterLast('.')
        return domain.contains('.') && tld in KNOWN_EMAIL_TLDS
    }

    fun looksLikeUpi(raw: String): Boolean {
        val t = raw.trim()
        if (t.contains(' ') || !UPI_REGEX.matches(t)) return false
        val handle = t.substringAfter('@').lowercase()
        // UPI VPAs have no dot in the handle (e.g., name@okaxis, user@ybl, merchant@upi)
        return !handle.contains('.') && handle.length >= 2
    }

    fun looksLikeUrl(raw: String): Boolean = URL_REGEX.matches(raw.trim())

    fun looksLikeOtp(raw: String): Boolean {
        val t = raw.trim()
        if (OTP_PURE_REGEX.matches(t)) return true
        return t.length <= 120 && OTP_CONTEXT_REGEX.containsMatchIn(t) && Regex("\\b\\d{4,8}\\b").containsMatchIn(t)
    }

    fun looksLikeWifiPassword(raw: String): Boolean {
        val t = raw.trim()
        return t.length <= 300 && WIFI_REGEX.containsMatchIn(t) && (
            t.contains("WIFI:", ignoreCase = true) ||
                t.contains("P:", ignoreCase = true) ||
                Regex("(pass|psk|pwd)\\w*\\s*[:=]\\s*\\S+", RegexOption.IGNORE_CASE).containsMatchIn(t)
            )
    }

    fun looksLikeBankAccount(raw: String): Boolean {
        val t = raw.trim()
        if (IFSC_REGEX.containsMatchIn(t.uppercase())) return true
        return BANK_CONTEXT_REGEX.containsMatchIn(t) && Regex("\\d{8,18}").containsMatchIn(t.replace(" ", "").replace("-", ""))
    }

    fun looksLikeTracking(raw: String): Boolean {
        val t = raw.trim().replace(" ", "")
        if (t.startsWith("+")) return false
        if (looksLikePhoneNumber(t) && t.length <= 15 && !t.startsWith("1Z")) {
            // Avoid misclassifying normal 10-digit phone numbers as tracking numbers.
            if (t.length < 12) return false
        }
        return TRACKING_REGEX.matches(t)
    }

    fun looksLikeJson(raw: String): Boolean {
        val t = raw.trim()
        if (t.length < 2) return false
        val isObj = t.startsWith("{") && t.endsWith("}")
        val isArr = t.startsWith("[") && t.endsWith("]")
        if (!isObj && !isArr) return false
        return t.contains(":") || (isArr && (t.contains(",") || t.contains("\"") || t.contains("{")))
    }

    fun looksLikeCode(raw: String): Boolean {
        val t = raw.trim()
        if (t.length < 12) return false
        val hasStructuredSyntax = (t.contains("{") && t.contains("}")) ||
            t.contains("=>") || t.contains("->") || t.contains("();") ||
            (t.contains("\n") && (t.contains("  ") || t.contains("\t")))
        return CODE_KEYWORD_REGEX.containsMatchIn(t) && (hasStructuredSyntax || t.contains("\n"))
    }

    fun classify(raw: String, hintType: String? = null): ClassificationResult {
        val t = raw.trim()
        if (t.isEmpty()) return ClassificationResult(ContentType.TEXT, Sensitivity.NORMAL)

        // Check high-sensitivity structured types first
        if (looksLikeWifiPassword(t)) return ClassificationResult(ContentType.WIFI_PASSWORD, Sensitivity.RESTRICTED)
        if (looksLikeBankAccount(t)) return ClassificationResult(ContentType.BANK_ACCOUNT, Sensitivity.SENSITIVE)
        if (looksLikeOtp(t)) return ClassificationResult(ContentType.OTP, Sensitivity.SENSITIVE)
        if (looksLikeUrl(t)) return ClassificationResult(ContentType.URL, Sensitivity.NORMAL)
        if (looksLikeEmail(t)) return ClassificationResult(ContentType.EMAIL, Sensitivity.NORMAL)
        if (looksLikeUpi(t)) return ClassificationResult(ContentType.UPI, Sensitivity.SENSITIVE)
        if (hintType == "call" || looksLikePhoneNumber(t)) return ClassificationResult(ContentType.PHONE, Sensitivity.NORMAL)
        if (looksLikeTracking(t)) return ClassificationResult(ContentType.TRACKING, Sensitivity.NORMAL)
        if (looksLikeJson(t)) return ClassificationResult(ContentType.JSON, Sensitivity.NORMAL)
        if (looksLikeCode(t)) return ClassificationResult(ContentType.CODE, Sensitivity.NORMAL)
        return ClassificationResult(ContentType.TEXT, Sensitivity.NORMAL)
    }

    fun formatDisplay(raw: String, type: ContentType = classify(raw).contentType): String {
        if (type != ContentType.PHONE) return raw
        val norm = normalizePhoneNumber(raw)
        return when {
            norm.startsWith("+91") && norm.length == 13 ->
                "+91 ${norm.substring(3, 8)} ${norm.substring(8)}"
            norm.startsWith("+1") && norm.length == 12 ->
                "+1 (${norm.substring(2, 5)}) ${norm.substring(5, 8)}-${norm.substring(8)}"
            norm.length == 10 && !norm.startsWith("+") ->
                "${norm.substring(0, 5)} ${norm.substring(5)}"
            else -> norm
        }
    }

    /** Safe metadata summary — NEVER returns raw clipboard text (S86). */
    fun safeMetadataSummary(contentType: ContentType, length: Int, sensitivity: Sensitivity): String =
        "type=${contentType.name} len=$length sensitivity=${sensitivity.name}"

    /** Masks sensitive content for notification/UI previews when protection is enabled. */
    fun maskIfSensitive(raw: String, sensitivity: Sensitivity, maskEnabled: Boolean): String {
        if (!maskEnabled || sensitivity == Sensitivity.NORMAL) return raw
        return when {
            raw.length <= 4 -> "••••"
            else -> "•••• ${raw.takeLast(2)}"
        }
    }
}
