package org.dockunlock.app;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * One-tap unlock for the Lenovo HA-200 Smart Dock speaker.
 *
 * BLE flow (same as the working DockUnlock test app and the Lenovo/Alexa dock code):
 *  1. BLE scan for names containing "Lenovo Smart Dock "; strongest RSSI wins (picker if >1).
 *  2. connectGatt (3-arg, as in the test app), discoverServices.
 *  3. Write the tablet's own BT MAC as 6 raw bytes, display order, default write type (with response)
 *     to service D7AAEA88-4B83-493C-B6CF-1C5BD964E34C / char 72E8A3F7-62B5-4133-B5F6-77DC10F37786.
 *  4. ~1.5 s after onCharacteristicWrite status=0: disconnect GATT, then tablet-initiated
 *     createBond() on the dock's CLASSIC address (BLE address, first byte inverted).
 *     The SYSTEM pairing dialog handles it. Never setPairingConfirmation / abortBroadcast
 *     (privileged; suppressed the popup in testing).
 *  5. If no pairing request/bond within 30 s: offer fallbacks (make device discoverable via the
 *     system ACTION_REQUEST_DISCOVERABLE prompt, re-send createBond, open Bluetooth settings).
 *  6. "Playing through dock" only when A2DP reports connected to the dock. A2DP can drop once
 *     right after bonding -> "Connect audio" (opens Bluetooth settings; public apps cannot call
 *     the hidden A2dp.connect()).
 *  No dock-charge / isDocked gate: the unlock works even when the dock is not charging the device.
 */
public class MainActivity extends Activity {
    static final String TAG = "DOCKUNLOCK";
    static final UUID SVC = UUID.fromString("D7AAEA88-4B83-493C-B6CF-1C5BD964E34C");
    static final UUID CHR = UUID.fromString("72E8A3F7-62B5-4133-B5F6-77DC10F37786");
    static final String PREFIX = "Lenovo Smart Dock ";

    static final long SCAN_MS = 8000;          // test app waited 8 s (vendor code: 5 s)
    static final long GATT_CONNECT_MS = 15000; // vendor GATT_RETRY_PERIOD_MS
    static final long PAIR_WAIT_MS = 60000;    // "no pairing after 60 s"
    static final long BOND_DELAY_MS = 1500;    // test app: createBond 1.5 s after write OK
    static final long FALLBACK_MS = 30000;     // offer fallbacks if no pairing popup by 30 s
    static final int REQ_DISCOVERABLE = 3;
    static final long A2DP_POLL_MS = 1000;

    static final int REQ_PERMS = 1;
    static final int REQ_ENABLE_BT = 2;

    enum State { IDLE, SEARCHING, PICK, FOUND, SENDING, UNLOCKED_WAIT_PAIR, PLAYING, AUDIO_DROPPED, ERROR }

    // Views
    View screenMain, screenMac, dockPicker;
    TextView status, detail, macValue, macSource, macError, logView, detailsToggle;
    ProgressBar progress;
    Button btnUnlock, btnRetry, btnConnectAudio, btnDiscoverable, btnPairAgain;
    LinearLayout dockList;
    EditText macInput;

    final Handler h = new Handler(Looper.getMainLooper());
    BluetoothAdapter adapter;
    BluetoothLeScanner scanner;
    BluetoothGatt gatt;
    BluetoothA2dp a2dp;
    boolean a2dpProxyRequested = false;

    State state = State.IDLE;
    int runId = 0;                 // bumps on every new run/cancel; stale callbacks check it
    long runStartMs = 0;           // elapsedRealtime at run start
    long connectedAtMs = -1;       // elapsedRealtime when chosen dock's A2DP connected (-1 = not seen)
    boolean a2dpUpAtStart = false; // chosen dock already had A2DP up when this run began
    boolean a2dpDroppedSinceStart = false;
    boolean scanning = false;
    boolean writeConfirmed = false;
    boolean pairingSeen = false;
    boolean bonded = false;
    boolean fallbackShown = false;
    int bondAttempts = 0;
    String classicAddr;
    String tabletMac;
    final Map<String, DockHit> hits = new LinkedHashMap<String, DockHit>();
    BluetoothDevice chosen;
    String chosenName;
    final StringBuilder logBuf = new StringBuilder();

    static final class DockHit {
        final BluetoothDevice device;
        String name;
        int rssi;
        DockHit(BluetoothDevice d, String n, int r) { device = d; name = n; rssi = r; }
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);

        screenMain = findViewById(R.id.screen_main);
        screenMac = findViewById(R.id.screen_mac);
        dockPicker = findViewById(R.id.dock_picker);
        status = (TextView) findViewById(R.id.status);
        detail = (TextView) findViewById(R.id.detail);
        macValue = (TextView) findViewById(R.id.mac_value);
        macSource = (TextView) findViewById(R.id.mac_source);
        macError = (TextView) findViewById(R.id.mac_error);
        logView = (TextView) findViewById(R.id.log);
        detailsToggle = (TextView) findViewById(R.id.details_toggle);
        progress = (ProgressBar) findViewById(R.id.progress);
        btnUnlock = (Button) findViewById(R.id.btn_unlock);
        btnRetry = (Button) findViewById(R.id.btn_retry);
        btnConnectAudio = (Button) findViewById(R.id.btn_connect_audio);
        btnDiscoverable = (Button) findViewById(R.id.btn_discoverable);
        btnPairAgain = (Button) findViewById(R.id.btn_pair_again);
        dockList = (LinearLayout) findViewById(R.id.dock_list);
        macInput = (EditText) findViewById(R.id.mac_input);

        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();

        btnUnlock.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onUnlockPressed(); }
        });
        btnRetry.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { onUnlockPressed(); }
        });
        btnConnectAudio.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openBluetoothSettings(); }
        });
        btnDiscoverable.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { requestDiscoverable(); }
        });
        btnPairAgain.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { createBondClassic("user tapped Send pairing request again"); }
        });
        findViewById(R.id.btn_change_mac).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showMacScreen(true); }
        });
        findViewById(R.id.btn_open_settings).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openDeviceInfo(); }
        });
        findViewById(R.id.btn_save_mac).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { saveMacFromInput(); }
        });
        findViewById(R.id.btn_cancel_mac).setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showMacScreen(false); }
        });
        detailsToggle.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean show = logView.getVisibility() != View.VISIBLE;
                logView.setVisibility(show ? View.VISIBLE : View.GONE);
                detailsToggle.setText(show ? "Hide technical details" : "Show technical details");
            }
        });

        registerBtReceiver();
        requestA2dpProxy();

        refreshMac();
        setState(State.IDLE, "Ready",
                "Put this device near the dock (the dock must be plugged into wall power), then tap Unlock Dock.");
        if (tabletMac == null) showMacScreen(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (state == State.AUDIO_DROPPED || waitingForPair()) {
            String up = a2dpDockConnected();
            if (up != null && isFreshA2dp()) onA2dpUp(up);
        }
    }

    @Override
    protected void onDestroy() {
        runId++;
        stopScan();
        closeGatt();
        try { unregisterReceiver(btRx); } catch (Exception ignored) { }
        try {
            if (a2dp != null && adapter != null) adapter.closeProfileProxy(BluetoothProfile.A2DP, a2dp);
        } catch (Exception ignored) { }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ MAC

    void refreshMac() {
        MacUtil.Found f = MacUtil.resolve(this, adapter);
        tabletMac = f.mac;
        macValue.setText(tabletMac == null ? "Not set" : tabletMac);
        macSource.setText(f.source);
    }

    void showMacScreen(boolean show) {
        screenMac.setVisibility(show ? View.VISIBLE : View.GONE);
        screenMain.setVisibility(show ? View.GONE : View.VISIBLE);
        macError.setVisibility(View.GONE);
        if (show && tabletMac != null) macInput.setText(tabletMac);
    }

    void saveMacFromInput() {
        String n = MacUtil.normalize(macInput.getText().toString());
        if (n == null) {
            macError.setText("That doesn't look like a Bluetooth address. Use the format XX:XX:XX:XX:XX:XX (letters A–F and digits).");
            macError.setVisibility(View.VISIBLE);
            return;
        }
        MacUtil.save(this, n);
        refreshMac();
        log("device BT MAC saved (entered by user): " + n);
        showMacScreen(false);
    }

    void openDeviceInfo() {
        try {
            startActivity(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS));
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Exception e2) {
                log("cannot open Settings: " + e2);
            }
        }
    }

    // ------------------------------------------------------------------ permissions

    List<String> missingPermissions() {
        List<String> need = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 31) {
            addIfMissing(need, Manifest.permission.BLUETOOTH_SCAN);
            addIfMissing(need, Manifest.permission.BLUETOOTH_CONNECT);
        } else if (Build.VERSION.SDK_INT >= 23) {
            // Android 6-11: BLE scans need location permission
            addIfMissing(need, Manifest.permission.ACCESS_FINE_LOCATION);
        }
        return need;
    }

    void addIfMissing(List<String> list, String p) {
        if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) list.add(p);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        super.onRequestPermissionsResult(req, perms, res);
        if (req != REQ_PERMS) return;
        if (missingPermissions().isEmpty()) {
            log("permissions granted");
            onUnlockPressed();
        } else {
            showError("Permission needed",
                    "Dock Unlock needs Bluetooth permission (and Location on Android 11 and older) to find the dock. Tap Try again and allow it.");
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_DISCOVERABLE) {
            log("discoverable prompt result=" + res + " (duration seconds if >0)");
            return;
        }
        if (req == REQ_ENABLE_BT) {
            if (isBtOn()) onUnlockPressed();
            else showError("Bluetooth is off", "Turn on Bluetooth, then tap Try again.");
        }
    }

    boolean isBtOn() {
        try { return adapter != null && adapter.isEnabled(); } catch (SecurityException e) { return false; }
    }

    boolean locationServicesOff() {
        // Only matters on Android 6-11, where BLE scan results are withheld if Location is off.
        if (Build.VERSION.SDK_INT < 23 || Build.VERSION.SDK_INT >= 31) return false;
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
                return lm != null && !lm.isLocationEnabled();
            }
            int mode = Settings.Secure.getInt(getContentResolver(), Settings.Secure.LOCATION_MODE,
                    Settings.Secure.LOCATION_MODE_OFF);
            return mode == Settings.Secure.LOCATION_MODE_OFF;
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------------ start

    void onUnlockPressed() {
        if (adapter == null) {
            showError("No Bluetooth", "This device has no Bluetooth adapter.");
            return;
        }
        refreshMac();
        if (tabletMac == null) { showMacScreen(true); return; }

        List<String> missing = missingPermissions();
        if (!missing.isEmpty()) {
            requestPermissions(missing.toArray(new String[0]), REQ_PERMS);
            return;
        }
        if (!isBtOn()) {
            try {
                startActivityForResult(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE), REQ_ENABLE_BT);
            } catch (Exception e) {
                showError("Bluetooth is off", "Turn on Bluetooth, then tap Try again.");
            }
            return;
        }
        if (locationServicesOff()) {
            showError("Turn on Location",
                    "On Android 11 and older, Bluetooth scanning only works when Location is turned on. Turn on Location, then tap Try again.");
            return;
        }
        startRun();
    }

    void startRun() {
        runId++;
        final int myRun = runId;
        stopScan();
        closeGatt();
        h.removeCallbacksAndMessages(null);
        hits.clear();
        scanFailCode = 0;
        chosen = null;
        chosenName = null;
        writeConfirmed = false;
        pairingSeen = false;
        bonded = false;
        fallbackShown = false;
        bondAttempts = 0;
        classicAddr = null;
        connectedAtMs = -1;
        runStartMs = SystemClock.elapsedRealtime();
        dockPicker.setVisibility(View.GONE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        setState(State.SEARCHING, "Searching", "Looking for a Lenovo Smart Dock nearby…");
        log("--- new run, device BT MAC " + tabletMac);

        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) { showError("Bluetooth is off", "Turn on Bluetooth, then tap Try again."); return; }
            ScanSettings ss = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build();
            scanner.startScan(null, ss, scanCb);
            scanning = true;
        } catch (SecurityException e) {
            showError("Permission needed", "Bluetooth permission was denied. Allow it, then tap Try again.");
            return;
        }

        h.postDelayed(new Runnable() {
            public void run() { if (myRun == runId) onScanDone(); }
        }, SCAN_MS);
    }

    // ------------------------------------------------------------------ scan

    final ScanCallback scanCb = new ScanCallback() {
        @Override
        public void onScanResult(int cbType, final ScanResult r) {
            BluetoothDevice d = r.getDevice();
            String name = null;
            try { name = d.getName(); } catch (SecurityException ignored) { }
            if (name == null && r.getScanRecord() != null) name = r.getScanRecord().getDeviceName();
            if (name == null || !name.contains(PREFIX)) return;
            final String fName = name;
            h.post(new Runnable() {
                public void run() {
                    if (state != State.SEARCHING) return;
                    BluetoothDevice dev = r.getDevice();
                    String addr = dev.getAddress();
                    DockHit hit = hits.get(addr);
                    if (hit == null) {
                        hits.put(addr, new DockHit(dev, fName, r.getRssi()));
                        log("seen " + fName + " " + addr + " rssi=" + r.getRssi());
                    } else if (r.getRssi() > hit.rssi) {
                        hit.rssi = r.getRssi();
                    }
                }
            });
        }
        @Override
        public void onScanFailed(final int error) {
            h.post(new Runnable() {
                public void run() {
                    scanFailCode = error;
                    log("scanFailed=" + error);
                }
            });
        }
    };

    void stopScan() {
        if (scanning && scanner != null) {
            try { scanner.stopScan(scanCb); } catch (Exception ignored) { }
        }
        scanning = false;
    }

    void onScanDone() {
        stopScan();
        if (hits.isEmpty() && scanFailCode != 0) {
            showError("Bluetooth scan failed",
                    "Android refused to start the Bluetooth scan (code " + scanFailCode + "). Wait about 30 seconds, make sure Bluetooth is on, then tap Try again.");
            return;
        }
        if (hits.isEmpty()) {
            showError("No dock found",
                    "Move this device closer to the dock and make sure the dock is plugged into wall power, then tap Try again.");
            return;
        }
        if (hits.size() == 1) {
            DockHit only = hits.values().iterator().next();
            selectDock(only);
            return;
        }
        // More than one: let the user pick. Strongest first.
        List<DockHit> list = new ArrayList<DockHit>(hits.values());
        java.util.Collections.sort(list, new java.util.Comparator<DockHit>() {
            public int compare(DockHit a, DockHit b) { return b.rssi - a.rssi; }
        });
        setState(State.PICK, "Found " + list.size() + " docks", "Pick the dock you want to unlock (usually the closest, strongest signal).");
        dockList.removeAllViews();
        for (int i = 0; i < list.size(); i++) {
            final DockHit hit = list.get(i);
            Button b = new Button(this);
            String label = hit.name + "\n" + hit.device.getAddress() + "   signal " + hit.rssi + " dBm"
                    + (i == 0 ? "   (strongest)" : "");
            b.setText(label);
            b.setAllCaps(false);
            b.setTextColor(getResources().getColor(R.color.primary));
            b.setBackgroundResource(R.drawable.bg_button_secondary);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(8);
            b.setLayoutParams(lp);
            b.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    dockPicker.setVisibility(View.GONE);
                    selectDock(hit);
                }
            });
            dockList.addView(b);
        }
        dockPicker.setVisibility(View.VISIBLE);
    }

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    static String shortName(String name, String addr) {
        if (name != null) {
            int i = name.indexOf(PREFIX);
            if (i >= 0) {
                String s = name.substring(i + PREFIX.length()).trim();
                if (s.length() > 0) return s;
            }
        }
        return addr;
    }

    void selectDock(DockHit hit) {
        chosen = hit.device;
        chosenName = hit.name;
        a2dpUpAtStart = a2dpDockConnected() != null;
        a2dpDroppedSinceStart = false;
        if (a2dpUpAtStart) log("note: A2DP to this dock already connected before unlock");
        final int myRun = runId;
        setState(State.FOUND, "Found dock " + shortName(chosenName, chosen.getAddress()),
                "Connecting to the dock…");
        log("connecting GATT to " + chosen.getAddress() + " (" + chosenName + ")");
        try {
            // Same 3-arg call as the working test app.
            gatt = chosen.connectGatt(this, false, gattCb);
        } catch (SecurityException e) {
            showError("Permission needed", "Bluetooth permission was denied. Allow it, then tap Try again.");
            return;
        }
        h.postDelayed(new Runnable() {
            public void run() {
                if (myRun != runId) return;
                if (state == State.FOUND) {
                    showError("Couldn't connect to the dock",
                            "The dock was found but didn't connect. Move this device closer to the dock, check the dock's wall power, then tap Try again.");
                }
            }
        }, GATT_CONNECT_MS);
    }

    // ------------------------------------------------------------------ GATT

    final BluetoothGattCallback gattCb = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(final BluetoothGatt g, final int st, final int newState) {
            h.post(new Runnable() { public void run() { handleConn(g, st, newState); } });
        }
        @Override
        public void onServicesDiscovered(final BluetoothGatt g, final int st) {
            h.post(new Runnable() { public void run() { handleServices(g, st); } });
        }
        @Override
        public void onCharacteristicWrite(final BluetoothGatt g, final BluetoothGattCharacteristic c, final int st) {
            h.post(new Runnable() { public void run() { handleWrite(g, c, st); } });
        }
    };

    void handleConn(BluetoothGatt g, int st, int newState) {
        if (g != gatt) { log("ignoring stale gatt callback"); return; }
        log("gatt state status=" + st + " newState=" + newState);
        if (newState == BluetoothProfile.STATE_CONNECTED) {
            if (state != State.FOUND) return;
            try {
                boolean ok = g.discoverServices();
                log("discoverServices submitted=" + ok);
            } catch (SecurityException e) {
                showError("Permission needed", "Bluetooth permission was denied.");
            }
        } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
            if (writeConfirmed) {
                // Expected: the dock drops GATT after accepting the MAC.
                log("gatt disconnected after unlock (expected)");
                closeGatt();
            } else if (state == State.SENDING) {
                // Give a pending write confirmation a moment to arrive before calling it a failure.
                final int myRun = runId;
                final int fst = st;
                h.postDelayed(new Runnable() {
                    public void run() {
                        if (myRun != runId || writeConfirmed || state != State.SENDING) return;
                        showError("The unlock failed",
                                "The dock disconnected before it confirmed the unlock (status " + fst + "). Move this device closer to the dock, check the dock's wall power, then tap Try again.");
                    }
                }, 2000);
            } else if (state == State.FOUND) {
                showError("Couldn't connect to the dock",
                        "The connection to the dock dropped before the unlock was sent (status " + st + "). Move this device closer to the dock, check the dock's wall power, then tap Try again.");
            }
        }
    }

    void handleServices(BluetoothGatt g, int st) {
        if (g != gatt || state != State.FOUND) return;
        log("servicesDiscovered status=" + st);
        if (st != BluetoothGatt.GATT_SUCCESS) {
            showError("Couldn't unlock the dock", "Reading the dock's Bluetooth services failed (status " + st + "). Tap Try again.");
            return;
        }
        BluetoothGattService s = g.getService(SVC);
        if (s == null) {
            log("service missing; services seen:");
            for (BluetoothGattService x : g.getServices()) log("  svc " + x.getUuid());
            showError("This doesn't look like an HA-200 dock",
                    "The device named \"" + chosenName + "\" doesn't have the dock unlock service. Pick another dock or tap Try again.");
            return;
        }
        BluetoothGattCharacteristic c = s.getCharacteristic(CHR);
        if (c == null) {
            showError("This doesn't look like an HA-200 dock",
                    "The dock unlock setting wasn't found on this device. Tap Try again.");
            return;
        }
        int props = c.getProperties();
        log("char props=0x" + Integer.toHexString(props)
                + " write=" + ((props & BluetoothGattCharacteristic.PROPERTY_WRITE) != 0)
                + " writeNoResp=" + ((props & BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0));

        byte[] mac;
        try {
            mac = MacUtil.toBytesDisplayOrder(tabletMac);
        } catch (Exception e) {
            showMacScreen(true);
            return;
        }
        setState(State.SENDING, "Sending unlock", "Sending this device's Bluetooth address to the dock…");
        c.setValue(mac);
        c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
        boolean ok;
        try {
            ok = g.writeCharacteristic(c);
        } catch (SecurityException e) {
            showError("Permission needed", "Bluetooth permission was denied.");
            return;
        }
        log("writeCharacteristic submitted=" + ok + " bytes=" + MacUtil.toHex(mac));
        if (!ok) {
            showError("The unlock failed", "This device couldn't send the unlock to the dock. Tap Try again.");
            return;
        }
        final int myRun = runId;
        h.postDelayed(new Runnable() {
            public void run() {
                if (myRun == runId && state == State.SENDING) {
                    showError("The unlock failed", "The dock didn't confirm the unlock. Tap Try again.");
                }
            }
        }, 10000);
    }

    void handleWrite(BluetoothGatt g, BluetoothGattCharacteristic c, int st) {
        if (g != gatt) return;
        if (!CHR.equals(c.getUuid())) return;
        log("onCharacteristicWrite status=" + st + " (0=OK) uuid=" + c.getUuid());
        if (state != State.SENDING) return;
        if (st != BluetoothGatt.GATT_SUCCESS) {
            showError("The unlock failed", "The dock rejected the unlock (status " + st + "). Tap Try again.");
            return;
        }
        writeConfirmed = true;
        setState(State.UNLOCKED_WAIT_PAIR, "Unlocked",
                "Asking the dock to pair… When the Pair popup appears, tap Pair.");
        final int myRun = runId;
        h.postDelayed(new Runnable() {
            public void run() {
                if (myRun != runId || state != State.UNLOCKED_WAIT_PAIR) return;
                // Test app: disconnect GATT 1.5 s after write OK, then createBond on classic address.
                if (gatt != null) {
                    try { gatt.disconnect(); } catch (Exception ignored) { }
                }
                if (!bonded) createBondClassic("after unlock write");
            }
        }, BOND_DELAY_MS);
        startPairWait();
    }

    String dockClassicAddress() {
        if (chosen == null) return null;
        return MacUtil.invertFirstByte(chosen.getAddress());
    }

    /** Tablet-initiated pairing with the dock's classic (BR/EDR) address. Shows the system Pair dialog. */
    void createBondClassic(String why) {
        classicAddr = dockClassicAddress();
        if (classicAddr == null) { log("createBond skipped: no dock chosen"); return; }
        try {
            BluetoothDevice d = adapter.getRemoteDevice(classicAddr);
            int bs = d.getBondState();
            bondAttempts++;
            log("createBond classic " + classicAddr + " (" + why + ") bondState=" + bs + " attempt=" + bondAttempts);
            if (bs == BluetoothDevice.BOND_BONDED) {
                bonded = true;
                pairingSeen = true;
                if (waitingForPair()) {
                    detail.setText("This device is already paired with the dock. Waiting for audio…\n"
                            + "If audio doesn't connect, tap Connect audio and choose the dock under Bluetooth.");
                    showAudioHelpButtons(true);
                }
                return;
            }
            boolean ok = d.createBond();
            log("createBond submitted=" + ok);
        } catch (SecurityException e) {
            log("createBond: permission denied " + e);
        } catch (Exception e) {
            log("createBond err: " + e);
        }
    }

    void requestDiscoverable() {
        try {
            Intent i = new Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE);
            i.putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120);
            startActivityForResult(i, REQ_DISCOVERABLE);
            log("requested discoverable (system prompt)");
        } catch (Exception e) {
            log("discoverable request failed: " + e);
            openBluetoothSettings();
        }
    }

    void openBluetoothSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        } catch (Exception e) {
            log("cannot open Bluetooth settings: " + e);
        }
    }

    void showAudioHelpButtons(boolean show) {
        btnConnectAudio.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    void showPairFallbackButtons(boolean show) {
        btnDiscoverable.setVisibility(show ? View.VISIBLE : View.GONE);
        btnPairAgain.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    void closeGatt() {
        if (gatt != null) {
            try { gatt.close(); } catch (Exception ignored) { }
            gatt = null;
        }
    }

    // ------------------------------------------------------------------ pairing / A2DP

    final BroadcastReceiver btRx = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            String addr = null;
            try { addr = d == null ? null : d.getAddress(); } catch (SecurityException ignored) { }
            if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(a)) {
                log("PAIRING_REQUEST from " + addr + " (system dialog handles it)");
                if (isChosenDock(addr) && waitingForPair()) {
                    pairingSeen = true;
                    detail.setText("Pairing request received. Tap Pair.\nIf you don't see it, pull down the notification shade.");
                }
            } else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(a)) {
                int bs = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                int prev = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1);
                log("BOND_STATE_CHANGED " + addr + " state=" + bs + " previous=" + prev);
                if (isChosenDock(addr) && waitingForPair()) {
                    if (bs == BluetoothDevice.BOND_BONDED) {
                        bonded = true;
                        pairingSeen = true;
                        detail.setText("Paired with the dock. Waiting for audio to connect…");
                        showPairFallbackButtons(false);
                    } else if (bs == BluetoothDevice.BOND_NONE && prev == BluetoothDevice.BOND_BONDING) {
                        // Pairing attempt ended without bonding (e.g. popup missed or timed out).
                        bonded = false;
                        detail.setText("Pairing with the dock didn't complete. Try a fallback:\n"
                                + "1. Tap \"Make this device discoverable\" and allow it.\n"
                                + "2. Tap \"Send pairing request again\".\n"
                                + "3. Or open Bluetooth settings and tap the dock.");
                        showPairFallbackButtons(true);
                    }
                }
            } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(a)) {
                int cs = i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                log("A2DP_CONNECTION_STATE_CHANGED " + addr + " state=" + cs);
                if (!isChosenDock(addr)) return;
                if (cs == BluetoothProfile.STATE_CONNECTED) {
                    connectedAtMs = SystemClock.elapsedRealtime();
                    if ((waitingForPair() || state == State.AUDIO_DROPPED) && isFreshA2dp()) onA2dpUp(addr);
                } else if (cs == BluetoothProfile.STATE_DISCONNECTED) {
                    connectedAtMs = -1;
                    a2dpDroppedSinceStart = true;
                    if (state == State.PLAYING) {
                        setState(State.AUDIO_DROPPED, "Dock audio disconnected",
                                "The dock's audio connection dropped. It can drop once right after pairing. Tap Connect audio, then tap the dock under Settings > Connected devices (or Bluetooth).");
                        btnConnectAudio.setVisibility(View.VISIBLE);
                    }
                }
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                int bs = i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                if (bs == BluetoothAdapter.STATE_OFF && isRunning()) {
                    showError("Bluetooth turned off", "Turn Bluetooth back on, then tap Try again.");
                }
            }
        }
    };

    void registerBtReceiver() {
        IntentFilter f = new IntentFilter();
        f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        // Listen only. Never abort or auto-confirm the pairing request (that needs privileged rights).
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(btRx, f, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(btRx, f);
        }
    }

    void requestA2dpProxy() {
        if (adapter == null || a2dpProxyRequested) return;
        a2dpProxyRequested = true;
        try {
            adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    if (profile == BluetoothProfile.A2DP) a2dp = (BluetoothA2dp) proxy;
                }
                public void onServiceDisconnected(int profile) {
                    if (profile == BluetoothProfile.A2DP) a2dp = null;
                }
            }, BluetoothProfile.A2DP);
        } catch (Exception e) {
            log("a2dp proxy: " + e);
        }
    }

    boolean loggedStale = false;
    int scanFailCode = 0;

    /**
     * A2DP to the chosen dock counts only if it was not already up when the run started,
     * or if it dropped and came back during the run. Otherwise we can't attribute it to the unlock.
     */
    boolean isFreshA2dp() {
        if (!a2dpUpAtStart) return true;
        if (a2dpDroppedSinceStart && connectedAtMs >= runStartMs) return true;
        return false;
    }

    boolean waitingForPair() { return state == State.UNLOCKED_WAIT_PAIR; }

    boolean isRunning() {
        return state == State.SEARCHING || state == State.FOUND || state == State.SENDING
                || state == State.UNLOCKED_WAIT_PAIR || state == State.PICK;
    }

    /** True if addr is the chosen dock's BLE address or its classic address (first byte inverted). */
    boolean isChosenDock(String addr) {
        if (chosen == null || addr == null) return false;
        String ble = chosen.getAddress();
        if (ble.equalsIgnoreCase(addr)) return true;
        String classic = MacUtil.invertFirstByte(ble);
        return classic != null && classic.equalsIgnoreCase(addr);
    }

    void startPairWait() {
        final int myRun = runId;
        final long start = SystemClock.elapsedRealtime();
        final long deadline = start + PAIR_WAIT_MS;
        loggedStale = false;
        h.post(new Runnable() {
            public void run() {
                if (myRun != runId || !waitingForPair()) return;
                String up = a2dpDockConnected();
                if (up != null) {
                    if (isFreshA2dp()) { onA2dpUp(up); return; }
                    if (!loggedStale) {
                        loggedStale = true;
                        log("A2DP to dock " + up + " was already connected before this run; waiting to see if it stays up");
                    }
                }
                long elapsed = SystemClock.elapsedRealtime() - start;
                if (elapsed >= FALLBACK_MS && !fallbackShown && !pairingSeen && !bonded) {
                    fallbackShown = true;
                    log("no pairing request/bond after 30 s -> showing fallbacks");
                    detail.setText("No Pair popup yet. Try a fallback:\n"
                            + "1. Tap \"Make this device discoverable\" and allow it.\n"
                            + "2. Tap \"Send pairing request again\".\n"
                            + "3. Or open Bluetooth settings and tap the dock.\n"
                            + "Check the dock is plugged into wall power.");
                    showPairFallbackButtons(true);
                }
                if (SystemClock.elapsedRealtime() >= deadline) {
                    if (up != null) {
                        // Connected the whole time, but the link predates this run: don't claim success.
                        showError("Unlocked, but can't confirm dock audio",
                                "This device already had an audio connection to the dock before this run, so the app can't tell whether the unlock changed anything. Play something: if sound comes from the dock, it works. If not, move this device closer to the dock, check the dock's power, then tap Try again.");
                    } else if (pairingSeen) {
                        showError("Paired, but no audio from the dock yet",
                                "The dock paired, but the audio connection didn't come up within 60 seconds. Tap Connect audio, then tap the dock under Settings > Connected devices (or Bluetooth). If that doesn't help, check the dock's wall power and tap Try again.");
                        btnConnectAudio.setVisibility(View.VISIBLE);
                    } else {
                        showError("No pairing after 60 seconds",
                                "The unlock was sent, but pairing didn't complete. Try \"Make this device discoverable\", then \"Send pairing request again\". Check the dock is plugged into wall power, then tap Try again.");
                        showPairFallbackButtons(true);
                    }
                    return;
                }
                h.postDelayed(this, A2DP_POLL_MS);
            }
        });
    }

    /** Returns the connected A2DP address if it belongs to the chosen dock, else null. */
    String a2dpDockConnected() {
        if (a2dp == null) return null;
        try {
            List<BluetoothDevice> devs = a2dp.getConnectedDevices();
            for (BluetoothDevice d : devs) {
                if (isChosenDock(d.getAddress())) return d.getAddress();
            }
        } catch (SecurityException e) {
            log("a2dp getConnectedDevices: " + e);
        }
        return null;
    }

    void onA2dpUp(String addr) {
        if (!(waitingForPair() || state == State.AUDIO_DROPPED)) return;
        log("A2DP connected to dock " + addr);
        setState(State.PLAYING, "Playing through dock",
                "The dock's audio connection is up. Play something to check the sound comes from the dock.");
    }

    // ------------------------------------------------------------------ UI state

    void setState(State s, String title, String text) {
        state = s;
        status.setText(title);
        detail.setText(text);
        int color = R.color.text;
        if (s == State.PLAYING) color = R.color.ok;
        if (s == State.ERROR) color = R.color.err;
        if (s == State.UNLOCKED_WAIT_PAIR) color = R.color.primary;
        status.setTextColor(getResources().getColor(color));

        boolean busy = s == State.SEARCHING || s == State.FOUND || s == State.SENDING
                || s == State.UNLOCKED_WAIT_PAIR;
        progress.setVisibility(busy ? View.VISIBLE : View.GONE);

        btnUnlock.setVisibility(s == State.IDLE || s == State.PLAYING ? View.VISIBLE : View.GONE);
        btnUnlock.setText(s == State.PLAYING ? "Unlock again" : "Unlock Dock");
        btnUnlock.setEnabled(!busy);
        btnRetry.setVisibility(s == State.ERROR || s == State.PICK ? View.VISIBLE : View.GONE);
        btnRetry.setText(s == State.PICK ? "Search again" : "Try again");
        if (s == State.PICK) btnRetry.setBackgroundResource(R.drawable.bg_button_secondary);
        else btnRetry.setBackgroundResource(R.drawable.bg_button);
        btnRetry.setTextColor(s == State.PICK ? getResources().getColor(R.color.primary) : 0xFFFFFFFF);
        if (s != State.PICK) dockPicker.setVisibility(View.GONE);
        if (s != State.AUDIO_DROPPED && s != State.ERROR) btnConnectAudio.setVisibility(View.GONE);
        if (s == State.AUDIO_DROPPED) btnRetry.setVisibility(View.VISIBLE);
        if (s != State.UNLOCKED_WAIT_PAIR && s != State.ERROR) showPairFallbackButtons(false);
        if (!busy) getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (busy) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        log("state=" + s + " | " + title);
    }

    void showError(String title, String text) {
        stopScan();
        closeGatt();
        h.removeCallbacksAndMessages(null);
        setState(State.ERROR, title, text);
    }

    void log(String m) {
        Log.i(TAG, m);
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        logBuf.append(t).append("  ").append(m).append('\n');
        if (logBuf.length() > 20000) logBuf.delete(0, 5000);
        logView.setText(logBuf.toString());
    }
}
