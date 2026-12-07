package space.kscience.controls.ports

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.transform
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.readByteArray

/**
 * Splits this byte flow into messages ending with the specified delimiter.
 *
 * Each emitted byte array contains all bytes read since the previous delimiter,
 * including the delimiter bytes that completed the match. Bytes remaining after
 * the last complete delimiter are discarded when the flow completes.
 *
 * @param delimiter Non-empty byte sequence used to detect message boundaries.
 * @return A flow that emits byte arrays ending with the matched delimiter.
 */
public fun Flow<ByteArray>.withDelimiter(delimiter: ByteArray): Flow<ByteArray> {
    require(delimiter.isNotEmpty()) { "Delimiter must not be empty" }

    val output = Buffer()
    var matcherPosition = 0

    return transform { chunk ->
        chunk.forEach { byte ->
            output.writeByte(byte)
            //matching current symbol in delimiter
            if (byte == delimiter[matcherPosition]) {
                matcherPosition++
                if (matcherPosition == delimiter.size) {
                    //full match achieved, sending result
                    emit(output.readByteArray())
                    output.clear()
                    matcherPosition = 0
                }
            } else if (matcherPosition > 0) {
                //Reset matcher since full match not achieved
                matcherPosition = 0
            }
        }
    }.onCompletion {
        output.close()
    }
}

/**
 * Reads bytes from this source until the specified delimiter sequence is encountered.
 *
 * The returned byte array contains all bytes read, including the delimiter bytes.
 * The delimiter must not be empty.
 *
 * @param delimiter The byte sequence that marks the end of the data to read.
 * @return The bytes read from this source up to and including the delimiter.
 */
public fun Source.readUntil(delimiter: ByteArray): ByteArray{
    require(delimiter.isNotEmpty()) { "Delimiter must not be empty" }

    val output = Buffer()
    var matcherPosition = 0
    while (true){
        val byte = readByte()
        output.writeByte(byte)
        //matching current symbol in delimiter
        if (byte == delimiter[matcherPosition]) {
            matcherPosition++
            if (matcherPosition == delimiter.size) {
                //full match achieved, sending result
                return output.readByteArray()
            }
        } else if (matcherPosition > 0) {
            //Reset matcher since full match not achieved
            matcherPosition = 0
        }
    }
}

private fun Flow<ByteArray>.withFixedMessageSize(messageSize: Int): Flow<ByteArray> {
    require(messageSize > 0) { "Message size should be positive" }

    val output = Buffer()

    return transform { chunk ->
        val remaining: Int = (messageSize - output.size).toInt()
        if (chunk.size >= remaining) {
            output.write(chunk, endIndex = remaining)
            emit(output.readByteArray())
            output.clear()
            //write the remaining chunk fragment
            if (chunk.size > remaining) {
                output.write(chunk, startIndex = remaining)
            }
        } else {
            output.write(chunk)
        }
    }.onCompletion {
        output.close()
    }
}

/**
 * Splits this byte flow into string messages ending with the specified string delimiter.
 *
 * The delimiter is encoded to bytes and used to detect message boundaries. Each emitted
 * string contains all decoded bytes read since the previous delimiter, including the
 * delimiter that completed the match. Bytes remaining after the last complete delimiter
 * are discarded when the flow completes.
 *
 * @param delimiter Non-empty string used to detect message boundaries.
 * @return A flow that emits strings ending with the matched delimiter.
 */
public fun Flow<ByteArray>.withStringDelimiter(delimiter: String): Flow<String> {
    return withDelimiter(delimiter.encodeToByteArray()).map { it.decodeToString() }
}

public fun Source.readUntilStringDelimiter(delimiter: String): String {
    return readUntil(delimiter.encodeToByteArray()).decodeToString()
}

/**
 * A flow of delimited phrases
 */
public fun AsynchronousPort.delimitedIncoming(delimiter: ByteArray): Flow<ByteArray> =
    subscribe().withDelimiter(delimiter)

/**
 * A flow of delimited phrases with string content
 */
public fun AsynchronousPort.stringsDelimitedIncoming(delimiter: String): Flow<String> =
    subscribe().withStringDelimiter(delimiter)
