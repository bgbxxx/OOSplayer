package com.bgbxxx.originplayer.media

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaRouter2
import android.os.Build
import android.provider.Settings
import com.bgbxxx.originplayer.R

enum class AudioOutputType {
    SPEAKER,
    WIRED,
    BLUETOOTH
}

object AudioOutputHelper {

    private const val ACTION_SETTINGS_MEDIA_OUTPUT =
        "com.android.settings.panel.action.MEDIA_OUTPUT"
    private const val ACTION_LAUNCH_MEDIA_OUTPUT_DIALOG =
        "com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG"
    private const val EXTRA_PACKAGE_NAME = "package_name"

    private val mediaAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
    }

    fun resolveCurrentOutputType(context: Context): AudioOutputType {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return AudioOutputType.SPEAKER

        // On Android 13+, query the ACTIVE media routing devices rather than all connected devices
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activeDevices = runCatching {
                am.getAudioDevicesForAttributes(mediaAttributes)
            }.getOrNull()
            if (!activeDevices.isNullOrEmpty()) {
                return classifyDevices(activeDevices)
            }
        }

        val allOutputs = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        }.getOrNull() ?: return AudioOutputType.SPEAKER
        return classifyDevices(allOutputs)
    }

    private fun classifyDevices(devices: List<AudioDeviceInfo>): AudioOutputType {
        var hasWired = false
        for (dev in devices) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_HEARING_AID -> return AudioOutputType.BLUETOOTH

                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> hasWired = true
            }
        }
        return if (hasWired) AudioOutputType.WIRED else AudioOutputType.SPEAKER
    }

    fun iconResFor(type: AudioOutputType): Int = when (type) {
        AudioOutputType.BLUETOOTH -> R.drawable.ic_md3_bluetooth_audio
        AudioOutputType.WIRED -> R.drawable.ic_md3_headphones
        AudioOutputType.SPEAKER -> R.drawable.ic_md3_speaker
    }

    /**
     * Opens the native system media output switcher without extra permissions:
     * 1. Android 14+ official MediaRouter2.showSystemOutputSwitcher() API.
     * 2. Exported Settings / SystemUI media output dialog activities (if exposed by ROM).
     * 3. Fallback directly to Bluetooth / Connected audio devices settings (never a bare volume bar).
     */
    fun openOutputSwitcher(context: Context, activePackageName: String?): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val shownNative = runCatching {
                MediaRouter2.getInstance(context.applicationContext).showSystemOutputSwitcher()
            }.getOrDefault(false)
            if (shownNative) return true
        }

        val candidateIntents = listOf(
            Intent(ACTION_SETTINGS_MEDIA_OUTPUT).apply {
                if (!activePackageName.isNullOrBlank()) {
                    putExtra(EXTRA_PACKAGE_NAME, activePackageName)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
            Intent(ACTION_LAUNCH_MEDIA_OUTPUT_DIALOG).apply {
                setPackage("com.android.systemui")
                if (!activePackageName.isNullOrBlank()) {
                    putExtra(EXTRA_PACKAGE_NAME, activePackageName)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )

        for (intent in candidateIntents) {
            val launched = runCatching {
                val resolved = context.packageManager.resolveActivity(intent, 0)
                if (resolved?.activityInfo?.exported == true) {
                    context.startActivity(intent)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (launched) return true
        }

        return openBluetoothSettings(context)
    }

    fun openVolumePanel(context: Context): Boolean {
        val panelIntent = Intent(Settings.Panel.ACTION_VOLUME).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedPanel = runCatching {
            val resolved = context.packageManager.resolveActivity(panelIntent, 0)
            if (resolved?.activityInfo?.exported == true) {
                context.startActivity(panelIntent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (launchedPanel) return true

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return runCatching {
            am.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                AudioManager.ADJUST_SAME,
                AudioManager.FLAG_SHOW_UI
            )
        }.isSuccess
    }

    fun openBluetoothSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
