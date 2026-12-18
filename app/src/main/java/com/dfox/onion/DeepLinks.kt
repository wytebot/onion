package com.dfox.onion

/**
 * Reads onion://project/<id>. Only well-formed ids pass, and the caller still checks the project exists on this device.
 * Links never change data; they only open a project's Review screen.
 */
fun projectIdFromLink(scheme: String?, host: String?, firstSegment: String?): String? {
    if (scheme != "onion" || host != "project") return null
    val id = firstSegment ?: return null
    return id.takeIf { it.matches(Regex("[A-Za-z0-9-]{8,64}")) }
}
