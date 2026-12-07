package space.kscience.controls.serial

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.Buffer
import kotlinx.io.Source
import space.kscience.controls.api.LifecycleState
import space.kscience.controls.ports.SynchronousPort
import space.kscience.dataforge.context.Context
import space.kscience.dataforge.context.Factory
import space.kscience.dataforge.context.error
import space.kscience.dataforge.context.logger
import space.kscience.dataforge.meta.Meta
import space.kscience.dataforge.meta.int
import space.kscience.dataforge.meta.put
import space.kscience.dataforge.meta.string
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A port based on JSerialComm
 */
public class SynchronousSerialPort(
    override val context: Context,
    public val attributes: Meta,
    private val comPort: SerialPort,
) : SynchronousPort {

    override fun toString(): String = "port[${comPort.descriptivePortName}]"


    override suspend fun start() {
        if (!comPort.isOpen) {
            comPort.openPort()
        }
    }

    override val lifecycleState: LifecycleState
        get() = if(comPort.isOpen) LifecycleState.STARTED else LifecycleState.STOPPED


    override suspend fun stop() {
        if (comPort.isOpen) {
            comPort.closePort()
        }
    }

    private val mutex = Mutex()

    override suspend fun <R> respond(
        request: ByteArray,
        makeResponse: suspend Source.() -> R
    ): R = mutex.withLock {
        comPort.flushIOBuffers()
        comPort.writeBytes(request, request.size)
        val buffer = Buffer()

        val transferByteBuffer = ByteArray(8192)

        withContext(Dispatchers.IO) {
            launch {
                while (comPort.isOpen) {
                    try {
                        val available = comPort.bytesAvailable()
                        when {
                            available > 0 -> {
                                val read = comPort.readBytes(transferByteBuffer, available)
                                buffer.write(transferByteBuffer, read)
                            }

                            available < 0 -> break
                            else -> delay(2.milliseconds) // avoid busy loop
                        }
                    } catch (ex: Exception) {
                        if (ex is CancellationException) {
                            currentCoroutineContext().ensureActive()
                        }
                        logger.error(ex) { "Channel read error" }
                        delay(1.seconds)
                    }
                }
            }
            buffer.makeResponse()
        }
    }

    override suspend fun respondFixedMessageSize(request: ByteArray, responseSize: Int): ByteArray = mutex.withLock {
        runInterruptible {
            comPort.flushIOBuffers()
            comPort.writeBytes(request, request.size)
            val buffer = ByteArray(responseSize)
            comPort.readBytes(buffer, responseSize)
            buffer
        }
    }

    public companion object : Factory<SynchronousPort> {

        public fun build(
            context: Context,
            portName: String,
            baudRate: Int = 9600,
            dataBits: Int = 8,
            stopBits: Int = SerialPort.ONE_STOP_BIT,
            parity: Int = SerialPort.NO_PARITY,
            additionalConfig: SerialPort.() -> Unit = {},
        ): SynchronousSerialPort {
            val serialPort = SerialPort.getCommPort(portName).apply {
                setComPortParameters(baudRate, dataBits, stopBits, parity)
                additionalConfig()
            }
            val meta = Meta {
                "name" put "com://$portName"
                "type" put "serial"
                "baudRate" put serialPort.baudRate
                "dataBits" put serialPort.numDataBits
                "stopBits" put serialPort.numStopBits
                "parity" put serialPort.parity
            }
            return SynchronousSerialPort(context, meta, serialPort)
        }


        /**
         * Construct ComPort with given parameters
         */
        public suspend fun start(
            context: Context,
            portName: String,
            baudRate: Int = 9600,
            dataBits: Int = 8,
            stopBits: Int = SerialPort.ONE_STOP_BIT,
            parity: Int = SerialPort.NO_PARITY,
            additionalConfig: SerialPort.() -> Unit = {},
        ): SynchronousSerialPort = build(
            context = context,
            portName = portName,
            baudRate = baudRate,
            dataBits = dataBits,
            stopBits = stopBits,
            parity = parity,
            additionalConfig = additionalConfig
        ).apply { start() }


        override fun build(context: Context, meta: Meta): SynchronousPort {
            val name by meta.string { error("Serial port name not defined") }
            val baudRate by meta.int(9600)
            val dataBits by meta.int(8)
            val stopBits by meta.int(SerialPort.ONE_STOP_BIT)
            val parity by meta.int(SerialPort.NO_PARITY)
            return build(context, name, baudRate, dataBits, stopBits, parity)
        }
    }

}