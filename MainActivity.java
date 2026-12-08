package com.xblue.app;

import android.Manifest;
import android.app.Activity;
import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.provider.Settings;
import android.view.View;
import android.widget.*;
import java.util.*;

@SuppressWarnings({"MissingPermission", "deprecation"})
public class MainActivity extends Activity {
    static class Item { BluetoothDevice dev; String name; int rssi = -127; boolean ble; }

    private final LinkedHashMap<String, Item> found = new LinkedHashMap<>();
    private final List<Item> shown = new ArrayList<>();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private BluetoothGatt gatt;
    private ArrayAdapter<String> list;
    private TextView status;
    private Button scan;
    private boolean scanning;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(8, 28, 64));
        root.setFitsSystemWindows(true);
        root.setPadding(32, 32, 32, 32);
        TextView title = new TextView(this);
        title.setText("Xblue"); title.setTextSize(36); title.setTextColor(Color.WHITE);
        status = new TextView(this);
        status.setText("Tap Scan to find nearby devices");
        status.setTextColor(Color.rgb(140, 200, 255));
        scan = new Button(this);
        scan.setText("Scan");
        scan.setOnClickListener(v -> { if (scanning) stopScan(); else startScan(); });
        ListView view = new ListView(this);
        list = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, new ArrayList<>());
        view.setAdapter(list);
        view.setOnItemClickListener((p, v, i, id) -> connect(shown.get(i)));
        for (View x : new View[]{title, status, scan, view}) root.addView(x);
        setContentView(root);

        adapter = ((BluetoothManager) getSystemService(BLUETOOTH_SERVICE)).getAdapter();
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        registerReceiver(receiver, f);
    }

    private boolean permitted() {
        List<String> need = new ArrayList<>();
        need.add(Manifest.permission.ACCESS_FINE_LOCATION);
        need.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        if (Build.VERSION.SDK_INT >= 31) {
            need.add(Manifest.permission.BLUETOOTH_SCAN);
            need.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        for (String p : need)
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(need.toArray(new String[0]), 1);
                return false;
            }
        return true;
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        for (int x : r) if (x != PackageManager.PERMISSION_GRANTED) {
            status.setText("Allow Nearby devices and precise Location in app settings");
            return;
        }
        if (r.length > 0) startScan();
    }

    private void startScan() {
        if (adapter == null) { status.setText("This phone has no Bluetooth"); return; }
        if (!permitted()) return;
        if (!adapter.isEnabled()) {
            startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return;
        }
        found.clear(); refresh();
        for (BluetoothDevice d : adapter.getBondedDevices()) add(d, d.getName(), -127, false);
        scanner = adapter.getBluetoothLeScanner();
        ScanSettings.Builder s = new ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY);
        // Long range: also listen on Coded PHY when the phone supports it
        if (adapter.isLeCodedPhySupported()) s.setLegacy(false).setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED);
        if (scanner != null) scanner.startScan(null, s.build(), callback);
        adapter.startDiscovery();
        scanning = true;
        scan.setText("Stop");
        status.setText("Scanning... keep Location turned on");
        handler.postDelayed(this::stopScan, 20000);
    }

    private void stopScan() {
        if (!scanning) return;
        scanning = false;
        handler.removeCallbacksAndMessages(null);
        if (adapter.isEnabled()) {
            if (scanner != null) scanner.stopScan(callback);
            adapter.cancelDiscovery();
        }
        scan.setText("Scan");
        status.setText(found.size() + " devices. Tap one to connect");
    }

    private final ScanCallback callback = new ScanCallback() {
        @Override public void onScanResult(int type, ScanResult r) {
            add(r.getDevice(), r.getScanRecord() == null ? null : r.getScanRecord().getDeviceName(), r.getRssi(), true);
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (BluetoothDevice.ACTION_FOUND.equals(i.getAction()))
                add(d, i.getStringExtra(BluetoothDevice.EXTRA_NAME),
                    i.getShortExtra(BluetoothDevice.EXTRA_RSSI, (short) -127), false);
            else if (i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0) == BluetoothDevice.BOND_BONDED)
                status.setText("Paired");
        }
    };

    private void add(BluetoothDevice d, String name, int rssi, boolean ble) {
        Item x = found.get(d.getAddress());
        if (x == null) { x = new Item(); x.dev = d; found.put(d.getAddress(), x); }
        if (name != null) x.name = name;
        if (rssi != -127) x.rssi = rssi;
        x.ble |= ble;
        refresh();
    }

    private void refresh() {
        shown.clear(); shown.addAll(found.values());
        shown.sort((a, b) -> b.rssi - a.rssi);
        list.clear();
        for (Item x : shown) {
            String signal = x.rssi == -127 ? "saved" : x.rssi > -60 ? "very close" : x.rssi > -75 ? "near" : "far";
            list.add((x.name == null ? "Unnamed device" : x.name) + "\n" + x.dev.getAddress() + "   "
                + signal + (x.rssi == -127 ? "" : " (" + x.rssi + " dBm)"));
        }
    }

    private void connect(Item x) {
        stopScan();
        boolean le = x.dev.getType() == BluetoothDevice.DEVICE_TYPE_LE || (x.ble && x.dev.getType() == BluetoothDevice.DEVICE_TYPE_UNKNOWN);
        if (le) {
            if (gatt != null) gatt.close();
            status.setText("Connecting...");
            gatt = x.dev.connectGatt(this, false, new BluetoothGattCallback() {
                @Override public void onConnectionStateChange(BluetoothGatt g, int s, int state) {
                    runOnUiThread(() -> status.setText(state == BluetoothProfile.STATE_CONNECTED
                        ? "Connected" : "Disconnected. Move closer and tap again"));
                }
            }, BluetoothDevice.TRANSPORT_LE);
        } else if (x.dev.getBondState() == BluetoothDevice.BOND_BONDED) {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        } else {
            status.setText(x.dev.createBond() ? "Pairing..." : "Could not start pairing");
        }
    }

    @Override protected void onDestroy() {
        stopScan();
        if (gatt != null) gatt.close();
        unregisterReceiver(receiver);
        super.onDestroy();
    }
}
