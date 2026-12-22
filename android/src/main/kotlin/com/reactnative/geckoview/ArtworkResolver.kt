package com.reactnative.geckoview

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Resolves host-supplied artwork URIs to validated image bytes for the
 * platform media surface (sprint v0.4.0, A2 — the trusted-input path of
 * docs/DESIGN-artwork-override.md).
 *
 * Every rule here exists because the bytes cross a trust boundary twice:
 * once from the host into this process, and again from this process into
 * platform surfaces (launcher, lock screen, car media center) that decode
 * them in yet other processes. The resolver's job is to make the first
 * crossing honest:
 *
 * - **Bounded.** Reads stop at [MAX_BYTES]; larger input fails rather than
 *   taxing binder transactions and remote decoders with unbounded payloads.
 * - **Validated as an image.** Bytes are probe-decoded (bounds-only, no
 *   pixel allocation) so a host handing over a non-image learns so at
 *   supply time instead of rendering as a silent blank on every surface.
 * - **Scheme-restricted.** `content`, `file`, `http`, `https` only — the
 *   same input the contract documents. Downgrade redirects (https → http)
 *   are refused: the host chose a secure origin, and resolution must not
 *   quietly weaken that choice.
 *
 * The confused-deputy clause this class does NOT enforce, by design: the
 * URI is trusted input. If a host pipes page-derived artwork URLs into
 * this surface, the fetch happens with the host app's principal — the
 * exact deputy the page-artwork path was removed for. That is a host
 * contract violation the library documents but cannot detect, and no
 * amount of validation here would change it.
 *
 * All resolution is blocking I/O; callers choose the thread (the module
 * uses a dedicated executor — never the UI thread, never the shared
 * native-modules thread where a slow fetch would stall every other call).
 */
internal object ArtworkResolver {

    /** Generous for album art (typical: tens to low hundreds of KB). */
    const val MAX_BYTES = 1024 * 1024

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 5_000
    private const val MAX_REDIRECTS = 3

    sealed class Result {
        data class Success(val bytes: ByteArray) : Result() {
            // ByteArray needs explicit equality semantics for tests.
            override fun equals(other: Any?): Boolean =
                other is Success && bytes.contentEquals(other.bytes)
            override fun hashCode(): Int = bytes.contentHashCode()
        }

        /** Input could not be read, decoded, or was out of bounds. The
         * [reason] is diagnostic detail for the rejection message — never
         * sensitive (no response bodies, no headers). */
        data class Failure(val code: String, val reason: String) : Result()
    }

    /**
     * Production image validation: a bounds-only probe decode — positive
     * dimensions mean the bytes parse as an image. Injectable because
     * Robolectric's BitmapFactory shadow fabricates dimensions for any
     * input; unit tests pin the policy around a controlled probe, and the
     * framework decode itself is device-verified end to end.
     */
    internal val defaultImageProbe: (ByteArray) -> Boolean = { bytes ->
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        options.outWidth > 0 && options.outHeight > 0
    }

    fun resolve(
        context: Context,
        uriString: String,
        imageProbe: (ByteArray) -> Boolean = defaultImageProbe
    ): Result {
        val uri = try {
            Uri.parse(uriString)
        } catch (e: Exception) {
            return Result.Failure("ARTWORK_INVALID_URI", "Unparseable URI")
        }
        return when (uri.scheme?.lowercase()) {
            "content" -> resolveStream("content URI", imageProbe) {
                context.contentResolver.openInputStream(uri)
            }
            "file" -> {
                val path = uri.path
                    ?: return Result.Failure("ARTWORK_INVALID_URI", "file URI without a path")
                resolveStream("file", imageProbe) { File(path).inputStream() }
            }
            "http", "https" -> resolveHttp(uriString, MAX_REDIRECTS, imageProbe)
            else -> Result.Failure(
                "ARTWORK_INVALID_URI",
                "Unsupported scheme (content, file, http, https only): ${uri.scheme ?: "none"}"
            )
        }
    }

    private fun resolveHttp(
        urlString: String,
        redirectsLeft: Int,
        imageProbe: (ByteArray) -> Boolean
    ): Result {
        val connection = try {
            (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false // manual, so downgrades can be refused
            }
        } catch (e: Exception) {
            return Result.Failure("ARTWORK_INVALID_URI", "Malformed URL")
        }
        return try {
            connection.connect()
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                    ?: return Result.Failure("ARTWORK_FETCH_FAILED", "Redirect without Location")
                if (redirectsLeft <= 0) {
                    return Result.Failure("ARTWORK_FETCH_FAILED", "Too many redirects")
                }
                val from = URL(urlString)
                val to = URL(from, location) // resolves relative redirects
                val refusal = redirectRefusalReason(from, to)
                if (refusal != null) {
                    return Result.Failure("ARTWORK_FETCH_FAILED", refusal)
                }
                return resolveHttp(to.toString(), redirectsLeft - 1, imageProbe)
            }
            if (code !in 200..299) {
                return Result.Failure("ARTWORK_FETCH_FAILED", "HTTP $code")
            }
            readBounded(imageProbe) { connection.inputStream }
        } catch (e: Exception) {
            Result.Failure("ARTWORK_FETCH_FAILED", e.javaClass.simpleName)
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Pure redirect policy, extracted so the security rules are pinnable
     * without standing up a TLS server in tests: https→http downgrades are
     * refused (the host chose a secure origin; resolution must not quietly
     * weaken it), and non-http(s) targets are refused outright. Upgrades
     * and same-scheme hops are fine.
     */
    internal fun redirectRefusalReason(from: URL, to: URL): String? {
        if (!to.protocol.equals("http", true) && !to.protocol.equals("https", true)) {
            return "Redirect to unsupported scheme: ${to.protocol}"
        }
        if (from.protocol.equals("https", true) && to.protocol.equals("http", true)) {
            return "Refusing https to http downgrade redirect"
        }
        return null
    }

    private fun resolveStream(
        label: String,
        imageProbe: (ByteArray) -> Boolean,
        open: () -> InputStream?
    ): Result {
        return try {
            val stream = open()
                ?: return Result.Failure("ARTWORK_READ_FAILED", "Could not open $label")
            stream.use { readBounded(imageProbe) { it } }
        } catch (e: Exception) {
            Result.Failure("ARTWORK_READ_FAILED", e.javaClass.simpleName)
        }
    }

    /**
     * Reads at most MAX_BYTES + 1 so oversize is detected exactly rather
     * than silently truncated — a truncated image would either fail
     * validation anyway (wasting the read) or worse, decode as a cropped
     * artifact (wrong artwork, the worst failure direction).
     */
    private fun readBounded(imageProbe: (ByteArray) -> Boolean, open: () -> InputStream): Result {
        val bytes = open().use { stream ->
            val buffer = ByteArray(MAX_BYTES + 1)
            var total = 0
            while (total < buffer.size) {
                val read = stream.read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            if (total > MAX_BYTES) return Result.Failure(
                "ARTWORK_TOO_LARGE",
                "Exceeds ${MAX_BYTES / 1024} KiB cap"
            )
            buffer.copyOf(total)
        }
        if (bytes.isEmpty()) {
            return Result.Failure("ARTWORK_NOT_AN_IMAGE", "Empty input")
        }
        // The probe is a bounds-only decode in production: no pixel memory
        // is allocated, so even a hostile-dimensioned image costs nothing
        // here. The platform surfaces decode for real, but only after the
        // size cap above has bounded what they can be handed.
        if (!imageProbe(bytes)) {
            return Result.Failure("ARTWORK_NOT_AN_IMAGE", "Bytes do not decode as an image")
        }
        return Result.Success(bytes)
    }
}
