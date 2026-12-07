package space.kscience.controls.serial

import com.fazecast.jSerialComm.SerialPort
import kotlinx.coroutines.*
import org.slf4j.LoggerFactory
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.milliseconds

private val logger = LoggerFactory.getLogger("VirtualComBridge")

/**
 * Keeps a Linux `socat` bridge or an installed Windows com0com pair active until this job is cancelled.
 * On Windows, the persistent com0com pair is validated but never created, reconfigured, or removed.
 */
public fun CoroutineScope.launchVirtualComBridge(firstPort: String, secondPort: String): Job {
    val isWindows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    if (isWindows) {
        resolveNativeCom0ComPair(firstPort, secondPort)
        return launch(Dispatchers.IO) { awaitCancellation() }
    }

    val command = buildVirtualComBridgeCommand(firstPort, secondPort)

    return launch(Dispatchers.IO) {
        val process = ProcessBuilder(command).redirectErrorStream(true).start()
        val outputReader = launch(Dispatchers.IO) {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { logger.debug("socat: {}", it) }
                }
            } catch (failure: IOException) {
                if (isActive) throw failure
            }
        }

        try {
            while (process.isAlive) delay(100.milliseconds)
            outputReader.join()
            throw IllegalStateException("Virtual COM bridge exited with code ${process.exitValue()}")
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                stopBridgeProcess(process)
                outputReader.cancelAndJoin()
            }
        }
    }
}

internal fun buildVirtualComBridgeCommand(firstPort: String, secondPort: String): List<String> {
    validateVirtualPortPath(firstPort)
    validateVirtualPortPath(secondPort)
    require(firstPort != secondPort) { "Virtual COM bridge ports must be different" }

    val firstEndpoint = "PTY,link=$firstPort,raw,echo=0"
    val secondEndpoint = "PTY,link=$secondPort,raw,echo=0"
    return listOf("socat", "-d", "-d", firstEndpoint, secondEndpoint)
}

private fun validateVirtualPortPath(path: String) {
    require(path.startsWith('/') && path.length > 1) { "Virtual COM bridge paths must be absolute Linux paths" }
    require(path.split('/').drop(1).all { it.isNotEmpty() && it != "." && it != ".." }) {
        "Virtual COM bridge paths must not contain empty, '.' or '..' path segments"
    }
    require(path.all { it.isLetterOrDigit() || it == '/' || it == '.' || it == '_' || it == '-' }) {
        "Virtual COM bridge paths may contain only letters, digits, '/', '.', '_' and '-'"
    }
}

private fun stopBridgeProcess(process: Process) {
    if (process.isAlive) process.destroy()
    if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroy()
    if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
    process.waitFor()
}

internal data class Com0ComEndpoint(val deviceName: String, val portName: String?) {
    fun matches(name: String): Boolean =
        name.equals(deviceName, ignoreCase = true) || portName?.equals(name, ignoreCase = true) == true

    fun serialPortName(): String = portName ?: deviceName
}

internal data class Com0ComPair(val index: Int, val first: Com0ComEndpoint, val second: Com0ComEndpoint)

internal fun parseCom0ComPairs(output: String): List<Com0ComPair> {
    val endpointPattern = Regex(
        "^HKEY_LOCAL_MACHINE\\\\SYSTEM\\\\CurrentControlSet\\\\Enum\\\\com0com\\\\port\\\\(CNC([AB])(\\d+))\\\\Device Parameters$",
        RegexOption.IGNORE_CASE,
    )
    val portNamePattern = Regex("^\\s*PortName\\s+REG_SZ\\s+(.+?)\\s*$", RegexOption.IGNORE_CASE)
    val endpoints = mutableMapOf<Int, MutableMap<Char, Com0ComEndpoint>>()
    var currentEndpoint: Pair<Int, Char>? = null

    output.lineSequence().forEach { line ->
        val registryKey = line.trim()
        if (registryKey.startsWith("HKEY_", ignoreCase = true)) {
            val match = endpointPattern.matchEntire(registryKey)
            if (match == null) {
                currentEndpoint = null
                return@forEach
            }

            val deviceName = match.groupValues[1].uppercase()
            val side = match.groupValues[2].uppercase().single()
            val index = match.groupValues[3].toInt()
            val pairEndpoints = endpoints.getOrPut(index) { mutableMapOf() }
            require(pairEndpoints.put(side, Com0ComEndpoint(deviceName, null)) == null) {
                "Duplicate com0com endpoint $deviceName in Windows registry output"
            }
            currentEndpoint = index to side
            return@forEach
        }

        val endpointKey = currentEndpoint ?: return@forEach
        val portNameMatch = portNamePattern.matchEntire(line) ?: return@forEach
        val configuredName = portNameMatch.groupValues[1].takeUnless { it == "-" }
        val pairEndpoints = endpoints.getValue(endpointKey.first)
        pairEndpoints[endpointKey.second] = pairEndpoints.getValue(endpointKey.second).copy(portName = configuredName)
    }

    return endpoints.mapNotNull { (index, pairEndpoints) ->
        val first = pairEndpoints['A']
        val second = pairEndpoints['B']
        if (first != null && second != null) Com0ComPair(index, first, second) else null
    }.sortedBy { it.index }
}

internal fun resolveCom0ComPair(
    firstPort: String,
    secondPort: String,
    pairs: List<Com0ComPair>,
    availablePortNames: Collection<String>,
): Pair<String, String> {
    require(!firstPort.equals(secondPort, ignoreCase = true)) { "Virtual COM bridge ports must be different" }

    val matchingPair = pairs.firstNotNullOfOrNull { pair ->
        val firstEndpoint = listOf(pair.first, pair.second).firstOrNull { it.matches(firstPort) }
        val secondEndpoint = listOf(pair.first, pair.second).firstOrNull { it.matches(secondPort) }
        if (firstEndpoint != null && secondEndpoint != null && firstEndpoint != secondEndpoint) {
            firstEndpoint to secondEndpoint
        } else {
            null
        }
    } ?: throw IllegalArgumentException(
        "Virtual COM bridge ports $firstPort and $secondPort are not the two endpoints of one installed com0com pair",
    )

    val availableNames = availablePortNames.mapTo(mutableSetOf()) { it.uppercase() }
    val resolvedFirst = matchingPair.first.serialPortName()
    val resolvedSecond = matchingPair.second.serialPortName()
    require(resolvedFirst.uppercase() in availableNames) {
        "com0com endpoint $resolvedFirst is not available through jSerialComm"
    }
    require(resolvedSecond.uppercase() in availableNames) {
        "com0com endpoint $resolvedSecond is not available through jSerialComm"
    }
    return resolvedFirst to resolvedSecond
}

internal fun resolveNativeCom0ComPair(firstPort: String, secondPort: String): Pair<String, String> {
    val pairs = readInstalledCom0ComPairs()
    val availablePortNames = SerialPort.getCommPorts().map { it.systemPortName }
    return resolveCom0ComPair(firstPort, secondPort, pairs, availablePortNames)
}

private fun readInstalledCom0ComPairs(): List<Com0ComPair> {
    val registryPath = "HKLM\\SYSTEM\\CurrentControlSet\\Enum\\com0com\\port"
    val process = try {
        ProcessBuilder("reg.exe", "query", registryPath, "/s").redirectErrorStream(true).start()
    } catch (failure: IOException) {
        throw IllegalStateException("Could not start reg.exe to read installed com0com ports from the Windows registry", failure)
    }
    val outputReader = CompletableFuture.supplyAsync {
        process.inputStream.bufferedReader().use { it.readText() }
    }

    try {
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            process.waitFor()
            throw IllegalStateException("Timed out reading installed com0com port pairs from the Windows registry")
        }

        val output = try {
            outputReader.get(5, TimeUnit.SECONDS)
        } catch (failure: TimeoutException) {
            throw IllegalStateException("Timed out reading com0com registry query output", failure)
        }
        check(process.exitValue() == 0) {
            "Could not read installed com0com ports from the Windows registry: ${output.trim()}"
        }

        val pairs = parseCom0ComPairs(output)
        check(pairs.isNotEmpty()) {
            "No complete com0com port pairs were found in the Windows registry at $registryPath"
        }
        return pairs
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}