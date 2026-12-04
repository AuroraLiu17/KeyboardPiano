package com.smartype.piano

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Parcel
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent

internal enum class SmartypeFunctionMode { STANDARD, SYSTEM_SHORTCUTS, UNKNOWN }

private const val PICO_CONFIGURATION_INTERFACE = "com.pvr.configuration.IConfigServiceInterface"
private const val PICO_FUNCTION_MODE_KEY = "pxr.picokeyboard.fn.switch"

/** PICO OS 6.4 stores the switch in its read-only configuration service interface. */
internal fun readSmartypeFunctionMode(): SmartypeFunctionMode {
    val value = runCatching {
        val service = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "ConfigurationService") as? IBinder
        if (service?.interfaceDescriptor != PICO_CONFIGURATION_INTERFACE) return@runCatching null
        val request = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            request.writeInterfaceToken(PICO_CONFIGURATION_INTERFACE)
            request.writeInt(0)
            request.writeString(PICO_FUNCTION_MODE_KEY)
            request.writeString("unknown")
            if (!service.transact(IBinder.FIRST_CALL_TRANSACTION, request, reply, 0)) return@runCatching null
            reply.readException()
            reply.readString()
        } finally {
            reply.recycle()
            request.recycle()
        }
    }.getOrNull()
    return when (value) {
        "1" -> SmartypeFunctionMode.STANDARD
        "0" -> SmartypeFunctionMode.SYSTEM_SHORTCUTS
        else -> SmartypeFunctionMode.UNKNOWN
    }
}

internal fun isSmartypeF2Down(event: KeyEvent): Boolean {
    if (event.keyCode != KeyEvent.KEYCODE_F2 || event.action != KeyEvent.ACTION_DOWN ||
        event.repeatCount != 0 || event.isCanceled || !event.hasNoModifiers() ||
        !event.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false
    val device = event.device ?: return false
    if (device.isVirtual) return false
    val name = device.name.filter(Char::isLetterOrDigit)
    return name.contains("smartype", ignoreCase = true) || name.contains("smarttype", ignoreCase = true)
}

internal fun openSmartypeKeyboardSettings(context: Context): Boolean {
    val picoSettings = Intent("pui.settings.action.KEYBOARD_MOUSE_SETTINGS").setPackage("com.picovr.settings")
    return sequenceOf(picoSettings, Intent(Settings.ACTION_SETTINGS)).any { intent ->
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }
}
