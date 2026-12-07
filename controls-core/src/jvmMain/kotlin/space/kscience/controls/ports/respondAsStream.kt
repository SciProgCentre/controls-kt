package space.kscience.controls.ports

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.asInputStream
import space.kscience.controls.ports.SynchronousPort
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * Sends [request] through this synchronous port and exposes the response chunks as an [InputStream].
 *
 * @param R the result type produced by [transform].
 * @param request the request bytes to send.
 * @param transform a suspending function that consumes the response as an [InputStream] and produces a result.
 * @return the result produced by [transform].
 */
public suspend fun <R> SynchronousPort.respondAsStream(
    request: ByteArray,
    transform: suspend InputStream.() -> R,
): R = respond(request) {
    transform(asInputStream())
}