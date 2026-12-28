package com.openmipo.hub.core

import java.util.Locale

data class EmailValidationResult(
    val valid: Boolean,
    val normalized: String = "",
    val reason: String = "",
)

/**
 * Pure-Kotlin email format & domain guardrail (zero android.* imports).
 * Prevents typos (e.g., `gmail.coma`, `gmail.con`) and fake/non-existent TLDs
 * (e.g., `.abcdefg`, `.comaqqq`, `.invalid`) from reaching Cloud activation or causing SES bounces.
 */
object EmailValidator {

    private val LOCAL_PART_RE = Regex("^[a-z0-9.!#$%&'*+/=?^_`{|}~-]{1,64}$")
    private val DOMAIN_LABEL_RE = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
    private val PUNYCODE_TLD_RE = Regex("^xn--[a-z0-9]{2,59}$")

    private val RESERVED_DOMAINS = setOf(
        "example.com",
        "example.org",
        "example.net",
        "test.com",
        "localhost",
        "localhost.localdomain",
    )

    private val RESERVED_TLDS = setOf(
        "local",
        "localhost",
        "invalid",
        "test",
        "example",
        "internal",
        "lan",
        "home.arpa",
    )

    // Common misspellings of major consumer email domains -> suggested correction
    private val PROVIDER_TYPO_SUGGESTIONS = mapOf(
        "gamil.com" to "gmail.com",
        "gmial.com" to "gmail.com",
        "gmai.com" to "gmail.com",
        "gnail.com" to "gmail.com",
        "gmail.con" to "gmail.com",
        "gmail.cmo" to "gmail.com",
        "gmail.co" to "gmail.com",
        "gmail.cm" to "gmail.com",
        "gmail.om" to "gmail.com",
        "hotmial.com" to "hotmail.com",
        "hotmail.con" to "hotmail.com",
        "outlok.com" to "outlook.com",
        "outlook.con" to "outlook.com",
        "iclod.com" to "icloud.com",
        "icloud.con" to "icloud.com",
        "yaho.com" to "yahoo.com",
        "yahoo.con" to "yahoo.com",
        "msn.con" to "msn.com",
        "qq.con" to "qq.com",
        "163.con" to "163.com",
        "126.con" to "126.com",
    )

    // Major consumer mailbox providers whose valid primary TLD is `.com`
    private val STRICT_COM_PROVIDERS = setOf(
        "gmail",
        "googlemail",
        "icloud",
        "msn",
        "qq",
        "163",
        "126",
        "foxmail",
        "protonmail",
        "aol",
    )

    // Real IANA 2-letter ccTLDs (ISO 3166-1 alpha-2 + uk/eu)
    private val VALID_TWO_LETTER_TLDS = setOf(
        "ac", "ad", "ae", "af", "ag", "ai", "al", "am", "ao", "aq", "ar", "as", "at", "au", "aw", "ax", "az",
        "ba", "bb", "bd", "be", "bf", "bg", "bh", "bi", "bj", "bm", "bn", "bo", "br", "bs", "bt", "bw", "by", "bz",
        "ca", "cc", "cd", "cf", "cg", "ch", "ci", "ck", "cl", "cm", "cn", "co", "cr", "cu", "cv", "cw", "cx", "cy", "cz",
        "de", "dj", "dk", "dm", "do", "dz",
        "ec", "ee", "eg", "er", "es", "et", "eu",
        "fi", "fj", "fk", "fm", "fo", "fr",
        "ga", "gd", "ge", "gf", "gg", "gh", "gi", "gl", "gm", "gn", "gp", "gq", "gr", "gs", "gt", "gu", "gw", "gy",
        "hk", "hm", "hn", "hr", "ht", "hu",
        "id", "ie", "il", "im", "in", "io", "iq", "ir", "is", "it",
        "je", "jm", "jo", "jp",
        "ke", "kg", "kh", "ki", "km", "kn", "kp", "kr", "kw", "ky", "kz",
        "la", "lb", "lc", "li", "lk", "lr", "ls", "lt", "lu", "lv", "ly",
        "ma", "mc", "md", "me", "mg", "mh", "mk", "ml", "mm", "mn", "mo", "mp", "mq", "mr", "ms", "mt", "mu", "mv", "mw", "mx", "my", "mz",
        "na", "nc", "ne", "nf", "ng", "ni", "nl", "no", "np", "nr", "nu", "nz",
        "om",
        "pa", "pe", "pf", "pg", "ph", "pk", "pl", "pm", "pn", "pr", "ps", "pt", "pw", "py",
        "qa",
        "re", "ro", "rs", "ru", "rw",
        "sa", "sb", "sc", "sd", "se", "sg", "sh", "si", "sk", "sl", "sm", "sn", "so", "sr", "ss", "st", "su", "sv", "sx", "sy", "sz",
        "tc", "td", "tf", "tg", "th", "tj", "tk", "tl", "tm", "tn", "to", "tr", "tt", "tv", "tw", "tz",
        "ua", "ug", "uk", "us", "uy", "uz",
        "va", "vc", "ve", "vg", "vi", "vn", "vu",
        "wf", "ws",
        "ye", "yt",
        "za", "zm", "zw",
    )

    // Standard IANA gTLDs (classic + widely used modern gTLDs)
    private val VALID_GTLDS = setOf(
        "com", "net", "org", "edu", "gov", "mil", "int",
        "info", "biz", "name", "pro", "mobi", "tel", "asia", "jobs", "travel", "aero", "coop", "museum", "cat", "post",
        "app", "dev", "page", "cloud", "tech", "online", "site", "store", "shop", "web", "website", "blog",
        "xyz", "top", "vip", "club", "work", "world", "today", "news", "media", "live", "life", "love",
        "home", "house", "family", "care", "health", "clinic", "hospital", "med", "doctor", "dental",
        "email", "mail", "chat", "social", "community", "group", "team", "center", "studio", "agency", "design",
        "digital", "solutions", "services", "systems", "network", "company", "inc", "llc", "ltd", "corp",
        "finance", "financial", "bank", "capital", "fund", "ventures", "consulting", "partners", "law", "legal",
        "school", "academy", "college", "university", "institute", "education", "science", "research",
        "church", "charity", "ngo", "foundation", "org",
        "space", "zone", "plus", "one", "link", "click", "fun", "icu", "art", "run", "win", "wang", "xin",
        "global", "international", "earth", "city", "town", "nyc", "london", "tokyo", "berlin", "paris", "sydney",
        "photo", "photos", "video", "music", "games", "game", "gg", "press", "pub", "wiki", "guide", "help", "support",
        "security", "safe", "shield", "watch", "cam", "bot", "ai", "io",
    )

    fun validate(rawEmail: String): EmailValidationResult {
        val clean = rawEmail.trim().lowercase(Locale.US)
        if (clean.isBlank()) {
            return EmailValidationResult(false, reason = "Please enter an email address.")
        }
        if (clean.length > 254 || clean.any { it.isWhitespace() || it.code < 32 }) {
            return EmailValidationResult(false, reason = "Email address contains spaces or invalid characters.")
        }
        val atIndex = clean.indexOf('@')
        if (atIndex <= 0 || atIndex != clean.lastIndexOf('@') || atIndex == clean.lastIndex) {
            return EmailValidationResult(false, reason = "Please enter a valid email address (e.g. name@gmail.com).")
        }
        val local = clean.substring(0, atIndex)
        val domain = clean.substring(atIndex + 1)

        if (!LOCAL_PART_RE.matches(local) || local.startsWith('.') || local.endsWith('.') || local.contains("..")) {
            return EmailValidationResult(false, reason = "The name before '@' is not valid.")
        }
        if (domain.length < 4 || domain.length > 253 || !domain.contains('.') || domain.startsWith('.') || domain.endsWith('.') || domain.contains("..")) {
            return EmailValidationResult(false, reason = "Please enter a valid email domain (e.g. gmail.com).")
        }
        if (domain in RESERVED_DOMAINS) {
            return EmailValidationResult(false, reason = "Please enter your real email address instead of $domain.")
        }

        val labels = domain.split('.')
        if (labels.size < 2 || labels.any { !DOMAIN_LABEL_RE.matches(it) }) {
            return EmailValidationResult(false, reason = "Email domain format is invalid ($domain).")
        }

        val tld = labels.last()
        if (tld in RESERVED_TLDS) {
            return EmailValidationResult(false, reason = "Domain suffix '.$tld' cannot receive internet emails.")
        }

        PROVIDER_TYPO_SUGGESTIONS[domain]?.let { suggested ->
            return EmailValidationResult(
                valid = false,
                reason = "Invalid domain '$domain' — did you mean '$suggested'?",
            )
        }

        // Catch typos like gmail.coma, gmail.comaqqq, icloud.abcdefg, qq.com123
        if (labels.size == 2 && labels[0] in STRICT_COM_PROVIDERS && tld != "com") {
            return EmailValidationResult(
                valid = false,
                reason = "Invalid domain '$domain' — did you mean '${labels[0]}.com'?",
            )
        }

        val isKnownTld = when {
            tld.length == 2 -> tld in VALID_TWO_LETTER_TLDS
            tld.startsWith("xn--") -> PUNYCODE_TLD_RE.matches(tld)
            else -> tld in VALID_GTLDS
        }
        if (!isKnownTld) {
            return EmailValidationResult(
                valid = false,
                reason = "Unrecognized domain suffix '.$tld' — please double-check your email address.",
            )
        }

        return EmailValidationResult(valid = true, normalized = clean)
    }

    fun validateOptional(rawEmail: String): EmailValidationResult {
        if (rawEmail.trim().isBlank()) {
            return EmailValidationResult(valid = true, normalized = "")
        }
        return validate(rawEmail)
    }
}
