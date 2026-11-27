/*
 * Sets the VPN app's managed configuration, as an MDM would:
 *
 *   adb shell dpm set-device-owner com.pathfinder.vpn.testdpc/.AdminReceiver
 *   adb shell am broadcast -a com.pathfinder.vpn.testdpc.SET \
 *       -n com.pathfinder.vpn.testdpc/.SetRestrictionsReceiver --es json <base64 JSON object>
 *
 * The JSON object replaces the whole configuration; {} clears it. Base64 avoids shell quoting.
 */
package com.pathfinder.vpn.testdpc

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

class AdminReceiver : DeviceAdminReceiver()

/** Sets the VPN app's managed configuration as an MDM would (usage in the file header). */
class SetRestrictionsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = runCatching {
            val encoded = intent.getStringExtra("json") ?: error("missing extra 'json'")
            val json = JSONObject(String(Base64.decode(encoded, Base64.DEFAULT)))
            val dpm = context.getSystemService(DevicePolicyManager::class.java)
            val admin = ComponentName(context, AdminReceiver::class.java)
            dpm.setApplicationRestrictions(admin, TARGET, json.toBundle())
            json.keys().asSequence().toList()
        }
        result.fold(
            onSuccess = { Log.i(TAG, "restrictions set: $it"); resultData = "OK $it" },
            onFailure = { Log.e(TAG, "could not set restrictions", it); resultData = "ERROR ${it.message}" },
        )
    }

    private fun JSONObject.toBundle() = Bundle().also { bundle ->
        for (key in keys()) {
            when (val value = get(key)) {
                is String -> bundle.putString(key, value)
                is Boolean -> bundle.putBoolean(key, value)
                is Int -> bundle.putInt(key, value)
                // A nested object goes in as its JSON text, the way provisioning_payload is sent.
                is JSONObject -> bundle.putString(key, value.toString())
                is JSONArray -> bundle.putStringArray(key, Array(value.length()) { value.getString(it) })
                else -> error("$key: unsupported value $value")
            }
        }
    }

    private companion object {
        const val TARGET = "com.pathfinder.vpn"
        const val TAG = "TestDpc"
    }
}
