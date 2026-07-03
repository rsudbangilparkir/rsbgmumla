package se.lublin.mumla.ptt;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import androidx.core.content.ContextCompat;

import java.util.Collections;
import java.util.UUID;

/**
 * Settings-only scanner for YPC21 / PTT-Z01 compatible BLE push-to-talk buttons.
 *
 * This scanner never drives push-to-talk state. It only discovers compatible
 * devices so the user can explicitly select and store an address.
 */
public class Ypc21BlePttScanner {
    private static final String TAG = Ypc21BlePttScanner.class.getName();

    private static final UUID YPC21_SERVICE_UUID =
            UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");

    public interface Listener {
        void onCandidate(Candidate candidate);
        void onScanFailed();
    }

    public static class Candidate {
        public final String name;
        public final String address;
        public final int rssi;

        Candidate(String name, String address, int rssi) {
            this.name = name;
            this.address = address;
            this.rssi = rssi;
        }
    }

    private final Context mContext;
    private final Listener mListener;
    private final Handler mMainHandler;

    private ScanCallback mScanCallback;
    private boolean mStarted;

    public Ypc21BlePttScanner(Context context, Listener listener) {
        mContext = context.getApplicationContext();
        mListener = listener;
        mMainHandler = new Handler(Looper.getMainLooper());
    }

    public void start() {
        mMainHandler.post(() -> {
            if (mStarted) {
                return;
            }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                Log.w(TAG, "BLE PTT scan requires Android 5.0 or newer.");
                mListener.onScanFailed();
                return;
            }

            if (!hasBluetoothScanPermission()) {
                Log.w(TAG, "BLE PTT scan permission is missing.");
                mListener.onScanFailed();
                return;
            }

            BluetoothAdapter adapter = getBluetoothAdapter();
            if (adapter == null || !adapter.isEnabled()) {
                Log.w(TAG, "Bluetooth adapter is unavailable or disabled.");
                mListener.onScanFailed();
                return;
            }

            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                Log.w(TAG, "BLE scanner is unavailable.");
                mListener.onScanFailed();
                return;
            }

            mScanCallback = new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    handleScanResult(result);
                }

                @Override
                public void onScanFailed(int errorCode) {
                    Log.w(TAG, "BLE PTT scan failed: " + errorCode);
                    mListener.onScanFailed();
                }
            };

            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            ScanFilter filter = new ScanFilter.Builder()
                    .setServiceUuid(new ParcelUuid(YPC21_SERVICE_UUID))
                    .build();

            try {
                scanner.startScan(Collections.singletonList(filter), settings, mScanCallback);
                mStarted = true;
            } catch (SecurityException e) {
                Log.w(TAG, "BLE PTT scan was denied.", e);
                mListener.onScanFailed();
            }
        });
    }

    public void stop() {
        mMainHandler.post(() -> {
            if (!mStarted) {
                mScanCallback = null;
                return;
            }

            BluetoothAdapter adapter = getBluetoothAdapter();
            BluetoothLeScanner scanner = adapter == null ? null : adapter.getBluetoothLeScanner();

            try {
                if (scanner != null && mScanCallback != null) {
                    scanner.stopScan(mScanCallback);
                }
            } catch (SecurityException e) {
                Log.w(TAG, "BLE PTT stopScan was denied.", e);
            } finally {
                mStarted = false;
                mScanCallback = null;
            }
        });
    }

    private void handleScanResult(ScanResult result) {
        if (!mStarted || result == null) {
            return;
        }

        try {
            BluetoothDevice device = result.getDevice();
            if (device == null) {
                return;
            }

            String address = device.getAddress();
            if (address == null || !BluetoothAdapter.checkBluetoothAddress(address)) {
                return;
            }

            mListener.onCandidate(new Candidate(getDeviceName(result, device), address, result.getRssi()));
        } catch (SecurityException e) {
            Log.w(TAG, "BLE PTT scan result access was denied.", e);
            mListener.onScanFailed();
        }
    }

    private String getDeviceName(ScanResult result, BluetoothDevice device) {
        ScanRecord record = result.getScanRecord();
        String name = record == null ? null : record.getDeviceName();
        if (name != null && !name.trim().isEmpty()) {
            return name.trim();
        }

        if (!hasBluetoothConnectPermission()) {
            return null;
        }

        try {
            name = device.getName();
            return name == null || name.trim().isEmpty() ? null : name.trim();
        } catch (SecurityException e) {
            return null;
        }
    }

    private BluetoothAdapter getBluetoothAdapter() {
        BluetoothManager manager =
                (BluetoothManager) mContext.getSystemService(Context.BLUETOOTH_SERVICE);
        return manager == null ? null : manager.getAdapter();
    }

    private boolean hasBluetoothScanPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return hasPermission(Manifest.permission.BLUETOOTH_SCAN);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return hasPermission(Manifest.permission.ACCESS_FINE_LOCATION);
        }

        return true;
    }

    private boolean hasBluetoothConnectPermission() {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                || hasPermission(Manifest.permission.BLUETOOTH_CONNECT);
    }

    private boolean hasPermission(String permission) {
        return ContextCompat.checkSelfPermission(mContext, permission)
                == PackageManager.PERMISSION_GRANTED;
    }
}
