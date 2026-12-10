package lt.strikkz.phevmonitor.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import lt.strikkz.phevmonitor.Prefs
import lt.strikkz.phevmonitor.data.CarSession
import lt.strikkz.phevmonitor.data.LinkState
import lt.strikkz.phevmonitor.obd.BleTransport
import lt.strikkz.phevmonitor.obd.ClassicBtTransport
import lt.strikkz.phevmonitor.obd.Transport
import lt.strikkz.phevmonitor.obd.WifiTransport

private enum class Kind(val title: String) { Classic("Bluetooth"), Ble("Bluetooth LE"), Wifi("Wi‑Fi") }

private fun btPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

private fun hasAll(ctx: Context, perms: Array<String>) =
    perms.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

@SuppressLint("MissingPermission")
@Composable
fun ConnectScreen(session: CarSession, prefs: Prefs, onConnected: () -> Unit) {
    val ctx = LocalContext.current
    val state by session.state.collectAsState()
    val console by session.console.collectAsState()
    var kind by remember { mutableStateOf(Kind.Classic) }
    var granted by remember { mutableStateOf(hasAll(ctx, btPermissions())) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasAll(ctx, btPermissions())
    }
    val btAdapter = remember { ctx.getSystemService(BluetoothManager::class.java)?.adapter }
    var wasConnected by remember { mutableStateOf(state is LinkState.Connected) }

    LaunchedEffect(state) {
        if (state is LinkState.Connected && !wasConnected) {
            wasConnected = true
            delay(600)
            onConnected()
        }
        if (state !is LinkState.Connected) wasConnected = false
    }

    fun start(t: Transport, key: String, name: String) {
        prefs.lastDevice = key
        prefs.lastDeviceName = name
        session.connect(t)
    }

    fun transportFor(key: String): Transport? {
        val parts = key.split(":", limit = 2)
        return when (parts[0]) {
            "classic" -> btAdapter?.getRemoteDevice(parts[1])?.let { ClassicBtTransport(it) }
            "ble" -> btAdapter?.getRemoteDevice(parts[1])?.let { BleTransport(ctx, it) }
            "wifi" -> {
                val hp = parts[1].split(":")
                WifiTransport(ctx, hp[0], hp.getOrNull(1)?.toIntOrNull() ?: 35000)
            }
            else -> null
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
    ) {
        SectionCard("Состояние") {
            when (val s = state) {
                LinkState.Disconnected -> Text("Не подключено")
                is LinkState.Connecting -> Text("${s.label}\n${s.step}")
                is LinkState.Connected -> Text("Подключено: ${s.label}\nАдаптер: ${s.adapter}\nНапряжение 12 В: ${s.voltage ?: "—"}")
                is LinkState.Failed -> Text("Не удалось: ${s.label}\n${s.message}", color = Bad)
            }
            Spacer(Modifier.height(10.dp))
            Row {
                val last = prefs.lastDevice
                if (state is LinkState.Connected || state is LinkState.Connecting) {
                    OutlinedButton(onClick = { session.disconnect() }) { Text("Отключиться") }
                } else if (last != null) {
                    Button(onClick = {
                        val needsBt = !last.startsWith("wifi")
                        if (needsBt && !granted) launcher.launch(btPermissions())
                        else transportFor(last)?.let { session.connect(it) }
                    }) { Text("Подключиться: ${prefs.lastDeviceName ?: last}") }
                }
            }
        }

        Hint("Включите зажигание (кнопка POWER до READY или хотя бы ON). Блок батареи отвечает и при зарядке.")

        Row(Modifier.padding(horizontal = 12.dp)) {
            Kind.entries.forEach { k ->
                FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.title) })
                Spacer(Modifier.width(8.dp))
            }
        }

        if (kind != Kind.Wifi && !granted) {
            SectionCard {
                Text("Нужно разрешение на Bluetooth, чтобы найти адаптер.")
                Spacer(Modifier.height(8.dp))
                Button(onClick = { launcher.launch(btPermissions()) }) { Text("Разрешить") }
            }
        }

        when (kind) {
            Kind.Classic -> if (granted) {
                val bonded = remember(granted) {
                    try { btAdapter?.bondedDevices?.toList().orEmpty() } catch (_: SecurityException) { emptyList() }
                }
                SectionCard("Сопряжённые устройства") {
                    if (bonded.isEmpty()) Text("Нет сопряжённых устройств.")
                    bonded.sortedByDescending { looksLikeObd(it.name) }.forEach { d ->
                        DeviceRow(d.name ?: "Без имени", d.address, looksLikeObd(d.name)) {
                            start(ClassicBtTransport(d), "classic:${d.address}", d.name ?: d.address)
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }) { Text("Открыть настройки Bluetooth") }
                }
                Hint("Если адаптера нет в списке: сначала выполните сопряжение в настройках Android (PIN обычно 1234 или 0000).")
            }

            Kind.Ble -> if (granted) BleScanner(btAdapter) { d ->
                start(BleTransport(ctx, d), "ble:${d.address}", d.name ?: d.address)
            }

            Kind.Wifi -> {
                var host by remember { mutableStateOf(prefs.wifiHost) }
                var port by remember { mutableStateOf(prefs.wifiPort.toString()) }
                SectionCard("Wi‑Fi адаптер") {
                    OutlinedTextField(host, { host = it.trim() }, label = { Text("IP-адрес") }, singleLine = true)
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        port, { port = it.filter(Char::isDigit) }, label = { Text("Порт") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                    Spacer(Modifier.height(10.dp))
                    Button(onClick = {
                        val p = port.toIntOrNull() ?: 35000
                        prefs.wifiHost = host
                        prefs.wifiPort = p
                        start(WifiTransport(ctx, host, p), "wifi:$host:$p", "Wi‑Fi $host")
                    }) { Text("Подключиться") }
                }
                Hint("Сначала подключите телефон к Wi‑Fi сети адаптера (обычно «WiFi_OBDII», адрес 192.168.0.10, порт 35000).")
            }
        }

        if (console.isNotEmpty()) {
            SectionCard("Обмен с адаптером") {
                Text(
                    console.takeLast(14).joinToString("\n"),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                    color = Muted
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

private fun looksLikeObd(name: String?): Boolean {
    val n = name?.uppercase() ?: return false
    return listOf("OBD", "ELM", "VLINK", "V-LINK", "VGATE", "ICAR", "KONNWEI", "OBDLINK", "CAR").any { n.contains(it) }
}

@Composable
private fun DeviceRow(name: String, address: String, highlight: Boolean, onClick: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
    ) {
        Text(name, color = if (highlight) Accent else MaterialTheme.colorScheme.onSurface)
        Text(address, style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun BleScanner(adapter: android.bluetooth.BluetoothAdapter?, onPick: (BluetoothDevice) -> Unit) {
    val found = remember { mutableStateListOf<BluetoothDevice>() }
    var scanning by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val callback = remember {
        object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val d = result.device
                if (found.none { it.address == d.address }) found.add(d)
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose { try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) {} }
    }
    SectionCard("Устройства BLE рядом") {
        Button(enabled = !scanning, onClick = {
            found.clear()
            scanning = true
            try { adapter?.bluetoothLeScanner?.startScan(callback) } catch (_: Exception) { scanning = false }
            scope.launch {
                delay(10_000)
                try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) {}
                scanning = false
            }
        }) { Text(if (scanning) "Поиск…" else "Искать (10 с)") }
        Spacer(Modifier.height(8.dp))
        found.sortedByDescending { looksLikeObd(it.name) }.forEach { d ->
            DeviceRow(d.name ?: "Без имени", d.address, looksLikeObd(d.name)) {
                try { adapter?.bluetoothLeScanner?.stopScan(callback) } catch (_: Exception) {}
                scanning = false
                onPick(d)
            }
        }
    }
}
