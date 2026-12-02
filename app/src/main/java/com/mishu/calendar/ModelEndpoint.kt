package com.mishu.calendar

private fun bareUrl(settings: ModelSettings) = settings.baseUrl.trim().trimEnd('/')

internal fun usesOllama(settings: ModelSettings): Boolean {
    val path = bareUrl(settings).substringAfter("://").substringAfter('/', "")
    return settings.apiKey.isBlank() && path.split('/').none { it == "v1" } &&
        !path.endsWith("chat/completions")
}

internal fun modelEndpoint(settings: ModelSettings): String {
    val root = bareUrl(settings)
    return if (usesOllama(settings)) {
        when {
            root.endsWith("/api/chat") -> root
            root.endsWith("/api") -> "$root/chat"
            else -> "$root/api/chat"
        }
    } else {
        when {
            root.endsWith("/chat/completions") -> root
            root.endsWith("/v1") -> "$root/chat/completions"
            else -> "$root/v1/chat/completions"
        }
    }
}
