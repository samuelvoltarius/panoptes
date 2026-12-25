package at.greenchili.surfmate.receiver

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import at.greenchili.surfmate.ble.BleZaehlung
import at.greenchili.surfmate.ble.HandyBluetooth
import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.1.43.51 „Fahrt ohne dein Handy“: sagt dem Daemon, welche gekoppelten Bluetooth-Geräte gerade verbunden sind (Manifest:
 * nur mit android.permission.DUMP). Sucht nichts, schaltet nichts ein, schreibt keine Namen oder Adressen ins Log.
 */
class HandyBluetoothReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != HandyBluetooth.AKTION) return
        resultData = try {
            antwort(context, intent.getLongExtra("seitMs", 0L), intent.getBooleanExtra("namen", false)).toString()
        } catch (t: Throwable) {
            Log.w("HandyBluetooth", "Lesen: ${t.javaClass.simpleName}")
            BleZaehlung.nicht(BleZaehlung.RECHT_FEHLT).toString()
        }
    }

    private fun antwort(c: Context, seitMs: Long, namen: Boolean): JSONObject {
        val adapter = (c.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return BleZaehlung.nicht(BleZaehlung.BT_FEHLT)
        if (!adapter.isEnabled) return BleZaehlung.nicht(BleZaehlung.BT_AUS)
        // Versteckte Methode, wie in BluetoothStateMonitor; fehlt sie, ist der Zustand unklar statt „nicht da“.
        val istVerbunden = BluetoothDevice::class.java.getMethod("isConnected")
        val jetzt = SystemClock.elapsedRealtime()
        val liste = JSONArray()
        for (d in adapter.bondedDevices) {
            val h = HandyBluetooth.kurzwert(d.address)
            if (h.isEmpty()) continue
            val da = istVerbunden.invoke(d) == true || HandyBluetooth.kuerzlich(h, jetzt, seitMs)
            val o = JSONObject().put("h", h).put("da", da)
            if (namen) o.put("name", (d.name ?: "").take(40))
            liste.put(o)
        }
        return JSONObject().put("ok", true).put("geraete", liste)
    }
}
