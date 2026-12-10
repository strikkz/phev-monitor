package lt.strikkz.phevmonitor.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/** A byte pipe to the OBD adapter. */
interface Transport {
    val label: String
    suspend fun open()
    suspend fun write(data: ByteArray)
    /** Next chunk of received bytes, or null after [timeoutMs]. */
    suspend fun read(timeoutMs: Long): ByteArray?
    fun close()
}

/** Common part for socket-like transports (classic Bluetooth, Wi-Fi). */
abstract class StreamTransport : Transport {
    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var reader: Job? = null
    protected var input: InputStream? = null
    protected var output: OutputStream? = null

    protected fun startReader() {
        val inp = input ?: return
        reader = CoroutineScope(Dispatchers.IO).launch {
            val buf = ByteArray(1024)
            try {
                while (isActive) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    if (n > 0) incoming.trySend(buf.copyOf(n))
                }
            } catch (_: Exception) {
            }
            incoming.close()
        }
    }

    override suspend fun write(data: ByteArray) = withContext(Dispatchers.IO) {
        val out = output ?: throw IllegalStateException("Нет соединения")
        out.write(data)
        out.flush()
    }

    override suspend fun read(timeoutMs: Long): ByteArray? =
        withTimeoutOrNull(timeoutMs) { incoming.receiveCatching().getOrNull() }

    override fun close() {
        reader?.cancel()
        try { input?.close() } catch (_: Exception) {}
        try { output?.close() } catch (_: Exception) {}
    }
}

@SuppressLint("MissingPermission")
class ClassicBtTransport(private val device: BluetoothDevice) : StreamTransport() {
    override val label: String = "Bluetooth: " + (device.name ?: device.address)
    private var socket: BluetoothSocket? = null

    override suspend fun open() = withContext(Dispatchers.IO) {
        try { BluetoothAdapter.getDefaultAdapter()?.cancelDiscovery() } catch (_: SecurityException) {}
        val sock = try {
            device.createRfcommSocketToServiceRecord(SPP).also { it.connect() }
        } catch (first: Exception) {
            // Many cheap adapters only answer on RFCOMM channel 1.
            try {
                val m = device.javaClass.getMethod("createRfcommSocket", Int::class.javaPrimitiveType)
                (m.invoke(device, 1) as BluetoothSocket).also { it.connect() }
            } catch (_: Exception) {
                throw first
            }
        }
        socket = sock
        input = sock.inputStream
        output = sock.outputStream
        startReader()
    }

    override fun close() {
        super.close()
        try { socket?.close() } catch (_: Exception) {}
    }

    companion object {
        val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
    }
}

class WifiTransport(private val context: Context, private val host: String, private val port: Int) : StreamTransport() {
    override val label: String = "Wi‑Fi: $host:$port"
    private var socket: Socket? = null

    override suspend fun open() = withContext(Dispatchers.IO) {
        // The adapter's Wi-Fi has no internet, so Android may route traffic to mobile data.
        // Create the socket on the Wi-Fi network explicitly.
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = cm?.allNetworks?.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
        val sock = wifi?.socketFactory?.createSocket() ?: Socket()
        sock.connect(InetSocketAddress(host, port), 5000)
        sock.tcpNoDelay = true
        socket = sock
        input = sock.getInputStream()
        output = sock.getOutputStream()
        startReader()
    }

    override fun close() {
        super.close()
        try { socket?.close() } catch (_: Exception) {}
    }
}

/** Bluetooth Low Energy adapters (Vgate iCar Pro BLE, Vlinker, OBDLink CX, many clones). */
@SuppressLint("MissingPermission")
class BleTransport(private val context: Context, private val device: BluetoothDevice) : Transport {
    override val label: String = "BLE: " + (device.name ?: device.address)

    private val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private var connected = CompletableDeferred<Unit>()
    private var discovered = CompletableDeferred<Unit>()
    private var descriptorDone = CompletableDeferred<Unit>()
    @Volatile private var writeDone: CompletableDeferred<Unit>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                val err = IllegalStateException("BLE отключено (код $status)")
                connected.completeExceptionally(err)
                discovered.completeExceptionally(err)
                descriptorDone.completeExceptionally(err)
                writeDone?.completeExceptionally(err)
                incoming.close()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) discovered.complete(Unit)
            else discovered.completeExceptionally(IllegalStateException("Сервисы BLE не найдены ($status)"))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            descriptorDone.complete(Unit)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            writeDone?.complete(Unit)
        }

        @Deprecated("Used on Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) {
                @Suppress("DEPRECATION")
                c.value?.let { incoming.trySend(it.copyOf()) }
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.trySend(value.copyOf())
        }
    }

    override suspend fun open() {
        connected = CompletableDeferred()
        discovered = CompletableDeferred()
        val g = withContext(Dispatchers.Main) {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } ?: throw IllegalStateException("Не удалось открыть BLE")
        gatt = g
        withTimeout(15000) { connected.await() }
        delay(300)
        g.discoverServices()
        withTimeout(15000) { discovered.await() }

        val (notify, write) = pickCharacteristics(g)
            ?: throw IllegalStateException("У этого BLE-устройства нет канала, похожего на OBD-адаптер")
        writeChar = write

        g.setCharacteristicNotification(notify, true)
        val cccd = notify.getDescriptor(CCCD)
        if (cccd != null) {
            descriptorDone = CompletableDeferred()
            val value = if (notify.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0)
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            else BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, value)
            } else {
                @Suppress("DEPRECATION")
                cccd.value = value
                @Suppress("DEPRECATION")
                g.writeDescriptor(cccd)
            }
            withTimeoutOrNull(5000) { descriptorDone.await() }
        }
    }

    private fun pickCharacteristics(g: BluetoothGatt): Pair<BluetoothGattCharacteristic, BluetoothGattCharacteristic>? {
        val services = g.services ?: return null
        val ordered = services.sortedBy { s ->
            val i = KNOWN_SERVICES.indexOf(s.uuid.toString().lowercase())
            if (i < 0) Int.MAX_VALUE else i
        }
        for (s in ordered) {
            val chars = s.characteristics ?: continue
            val notify = chars.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
            } ?: continue
            val write = chars.firstOrNull {
                it.properties and (BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
            } ?: continue
            return notify to write
        }
        return null
    }

    override suspend fun write(data: ByteArray) {
        val g = gatt ?: throw IllegalStateException("Нет соединения")
        val c = writeChar ?: throw IllegalStateException("Нет соединения")
        val noResponse = c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0
        val type = if (noResponse) BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        else BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        for (chunk in data.toList().chunked(20)) {
            val bytes = chunk.toByteArray()
            val done = CompletableDeferred<Unit>()
            writeDone = done
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, bytes, type)
            } else {
                @Suppress("DEPRECATION")
                c.writeType = type
                @Suppress("DEPRECATION")
                c.value = bytes
                @Suppress("DEPRECATION")
                g.writeCharacteristic(c)
            }
            withTimeoutOrNull(1000) { done.await() }
        }
    }

    override suspend fun read(timeoutMs: Long): ByteArray? =
        withTimeoutOrNull(timeoutMs) { incoming.receiveCatching().getOrNull() }

    override fun close() {
        try { gatt?.disconnect() } catch (_: Exception) {}
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private val KNOWN_SERVICES = listOf(
            "0000fff0-0000-1000-8000-00805f9b34fb",
            "0000ffe0-0000-1000-8000-00805f9b34fb",
            "000018f0-0000-1000-8000-00805f9b34fb",
            "e7810a71-73ae-499d-8c15-faa9aef0c3f2",
            "6e400001-b5a3-f393-e0a9-e50e24dcca9e",
        )
    }
}
