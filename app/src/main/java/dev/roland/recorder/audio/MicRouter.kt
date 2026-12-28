package dev.roland.recorder.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

enum class Mic { Phone, Bluetooth }

/** Knows which microphones exist and opens or closes the Bluetooth microphone link. */
class MicRouter(private val context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val _bluetoothName = MutableStateFlow<String?>(null)

    /** Name of the connected Bluetooth microphone, or null when there is none. */
    val bluetoothName: StateFlow<String?> = _bluetoothName.asStateFlow()

    private val linkUp = MutableStateFlow(false)
    private var linked = false

    init {
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>?) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>?) = refresh()
        }, null)
        ContextCompat.registerReceiver(context, object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent) {
                linkUp.value = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) == AudioManager.SCO_AUDIO_STATE_CONNECTED
            }
        }, IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED), ContextCompat.RECEIVER_EXPORTED)
        refresh()
    }

    private fun isBluetooth(device: AudioDeviceInfo) =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= 31 && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun headset(): AudioDeviceInfo? =
        if (Build.VERSION.SDK_INT >= 31) audio.availableCommunicationDevices.firstOrNull(::isBluetooth)
        else input(Mic.Bluetooth)

    private fun refresh() {
        _bluetoothName.value = headset()?.let { it.productName?.toString()?.ifBlank { null } ?: "Bluetooth" }
    }

    fun input(mic: Mic): AudioDeviceInfo? {
        val inputs = audio.getDevices(AudioManager.GET_DEVICES_INPUTS)
        return when (mic) {
            Mic.Bluetooth -> inputs.firstOrNull(::isBluetooth)
            Mic.Phone -> inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        }
    }

    fun micOf(device: AudioDeviceInfo?): Mic? = when {
        device == null -> null
        isBluetooth(device) -> Mic.Bluetooth
        else -> Mic.Phone
    }

    /** Opens the headset's microphone link. This takes about a second. Returns false if it did not come up. */
    @Suppress("DEPRECATION")
    suspend fun openBluetooth(): Boolean {
        val device = headset() ?: return false
        linked = true
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        val up = if (Build.VERSION.SDK_INT >= 31) {
            audio.setCommunicationDevice(device) && withTimeoutOrNull(5_000) {
                while (audio.communicationDevice?.id != device.id) delay(40)
                // Classic headsets report separately when sound can actually flow.
                if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) withTimeoutOrNull(3_000) { linkUp.first { it } }
                true
            } == true
        } else {
            audio.startBluetoothSco()
            audio.isBluetoothScoOn = true
            withTimeoutOrNull(5_000) { linkUp.first { it } } == true
        }
        if (!up) closeBluetooth()
        return up
    }

    @Suppress("DEPRECATION")
    fun closeBluetooth() {
        if (!linked) return
        linked = false
        if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice()
        else {
            audio.isBluetoothScoOn = false
            audio.stopBluetoothSco()
        }
        audio.mode = AudioManager.MODE_NORMAL
    }
}
