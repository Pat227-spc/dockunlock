package org.dockunlock.app;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import java.util.Locale;
import java.util.regex.Pattern;

/** Bluetooth-address helpers. No privileged APIs. */
public final class MacUtil {
    private MacUtil() {}

    static final String PREFS = "dockunlock";
    static final String KEY_MAC = "tablet_bt_mac";
    static final String KEY_MAC_SOURCE = "tablet_bt_mac_source";
    static final String PLACEHOLDER = "02:00:00:00:00:00";

    private static final Pattern MAC_RE =
            Pattern.compile("^([0-9A-F]{2}:){5}[0-9A-F]{2}$");

    /** Result of looking up the tablet's own Bluetooth address. */
    public static final class Found {
        public final String mac;     // null if unknown
        public final String source;  // human-readable source
        Found(String mac, String source) { this.mac = mac; this.source = source; }
    }

    /** Normalises user input: trims, upper-cases, turns '-' into ':'. Returns null if invalid. */
    public static String normalize(String s) {
        if (s == null) return null;
        String t = s.trim().toUpperCase(Locale.US).replace('-', ':').replace(" ", "");
        if (t.matches("^[0-9A-F]{12}$")) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 12; i += 2) {
                if (i > 0) b.append(':');
                b.append(t, i, i + 2);
            }
            t = b.toString();
        }
        if (!MAC_RE.matcher(t).matches()) return null;
        if (PLACEHOLDER.equals(t) || "00:00:00:00:00:00".equals(t)) return null;
        return t;
    }

    public static boolean isValid(String s) { return normalize(s) != null; }

    /**
     * Converts "AA:BB:CC:DD:EE:FF" to 6 raw bytes in display order.
     * Same as MacAddressUtil.getMacAddressInBytes in the Lenovo/Alexa dock code.
     */
    public static byte[] toBytesDisplayOrder(String mac) {
        String n = normalize(mac);
        if (n == null) throw new IllegalArgumentException("bad mac");
        String[] parts = n.split(":");
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) out[i] = (byte) Integer.parseInt(parts[i], 16);
        return out;
    }

    public static String toHex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02X", x & 0xFF));
        return sb.toString();
    }

    /**
     * Dock classic (BR/EDR) address = dock BLE address with the first byte bit-inverted.
     * From MacAddressUtil.convertBleAddressToDockAddress in the Lenovo/Alexa dock code.
     */
    public static String invertFirstByte(String addr) {
        String n = normalize(addr);
        if (n == null) return null;
        int first = Integer.parseInt(n.substring(0, 2), 16);
        return String.format(Locale.US, "%02X", (~first) & 0xFF) + n.substring(2);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String getSaved(Context c) {
        return normalize(prefs(c).getString(KEY_MAC, null));
    }

    /** User typed/pasted it. */
    public static void save(Context c, String mac) {
        prefs(c).edit().putString(KEY_MAC, normalize(mac)).putString(KEY_MAC_SOURCE, "user").apply();
    }

    private static void saveAuto(Context c, String mac) {
        prefs(c).edit().putString(KEY_MAC, normalize(mac)).putString(KEY_MAC_SOURCE, "auto").apply();
    }

    /**
     * Tries, in order: saved value, Settings.Secure "bluetooth_address",
     * Settings.System "BLUE_ADDRESS" (written by Lenovo's Bluetooth service on TB-X606F firmware),
     * BluetoothAdapter.getAddress(). Placeholder 02:00:00:00:00:00 is rejected.
     */
    public static Found resolve(Context c, BluetoothAdapter adapter) {
        String saved = getSaved(c);
        if (saved != null) {
            String src = prefs(c).getString(KEY_MAC_SOURCE, "user");
            return new Found(saved, "auto".equals(src) ? "Read automatically" : "Entered by you");
        }

        String v = readSetting(c, true, "bluetooth_address");
        if (v != null) { saveAuto(c, v); return new Found(v, "Read automatically"); }

        v = readSetting(c, false, "BLUE_ADDRESS");
        if (v != null) { saveAuto(c, v); return new Found(v, "Read automatically"); }

        try {
            if (adapter != null) {
                v = normalize(adapter.getAddress());
                if (v != null) { saveAuto(c, v); return new Found(v, "Read automatically"); }
            }
        } catch (Throwable ignored) { }
        return new Found(null, "Not available");
    }

    private static String readSetting(Context c, boolean secure, String key) {
        try {
            String v = secure
                    ? Settings.Secure.getString(c.getContentResolver(), key)
                    : Settings.System.getString(c.getContentResolver(), key);
            return normalize(v);
        } catch (Throwable t) {
            return null;
        }
    }
}
