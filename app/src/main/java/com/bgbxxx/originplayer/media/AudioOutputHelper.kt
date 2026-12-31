package com.bgbxxx.originplayer.media

import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.provider.Settings
import com.bgbxxx.originplayer.R

enum class AudioOutputType {
    SPEAKER,
    WIRED,
    BLUETOOTH
}

object AudioOutputHelper {

    private const val ACTION_LAUNCH_MEDIA_OUTPUT_DIALOG =
        "com.android.systemui.action.LAUNCH_MEDIA_OUTPUT_DIALOG"
    private const val EXTRA_PACKAGE_NAME = "package_name"

    fun resolveCurrentOutputType(context: Context): AudioOutputType {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return AudioOutputType.SPEAKER
        val devices = runCatching {
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        }.getOrNull() ?: return AudioOutputType.SPEAKER

        var hasWired = false
        for (dev in devices) {
            when (dev.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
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
     * Opens the native system media output dialog when exported by SystemUI,
     * otherwise displays the native Android 12+ volume/output switcher sheet without
     * requiring any extra permissions.
     */
    fun openOutputSwitcher(context: Context, activePackageName: String?): Boolean {
        val sysUiDialogIntent = Intent(ACTION_LAUNCH_MEDIA_OUTPUT_DIALOG).apply {
            setPackage("com.android.systemui")
            if (!activePackageName.isNullOrBlank()) {
                putExtra(EXTRA_PACKAGE_NAME, activePackageName)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val launchedDialog = runCatching {
            val resolved = context.packageManager.resolveActivity(sysUiDialogIntent, 0)
            if (resolved?.activityInfo?.exported == true) {
                context.startActivity(sysUiDialogIntent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
        if (launchedDialog) return true

        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null) {
            val showedVolumePanel = runCatching {
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    AudioManager.ADJUST_SAME,
                    AudioManager.FLAG_SHOW_UI
                )
            }.isSuccess
            if (showedVolumePanel) return true
        }
        return openBluetoothSettings(context)
    }

    fun openBluetoothSettings(context: Context): Boolean {
        val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
