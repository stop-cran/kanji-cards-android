package io.github.stopcran.kanji.ui

import io.github.stopcran.kanji.data.ContentResponse
import java.io.ByteArrayInputStream

/**
 * A 404 for release-asset requests: these archive fixtures model sources without a published package set, so production
 * sync falls back to the commit archive exactly as before indexed packages existed. Null for every other URL.
 */
internal fun unpublishedPackageSet(url: String): ContentResponse? =
    if (!url.contains("/releases/download/")) null else object : ContentResponse {
        override val code = 404
        override val body = ByteArrayInputStream(ByteArray(0))
        override fun header(name: String): String? = null
        override fun close() = Unit
    }
