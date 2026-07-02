package se.lublin.mumla.ptt;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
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

import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Minimal YPC21 / PTT-Z01 BLE push-to-talk input.
 *
 * First spike:
 * - Direct-connects to known YPC21 address.
 * - Falls back to BLE scan.
 * - Subscribes to FFE0/FFE1 notifications.
 * - Maps 0x01 to pressed and 0x00 to released.
 */
public class Ypc21BlePttInput {
    private static final String TAG = Ypc21BlePttInput.class.getName();


    private static final UUID YPC21_SERVICE_UUID =
            UUID.fromString("0000ffe0-0000-1000-8000-00805f9b34fb");
    private static final UUID YPC21_CHARACTERISTIC_UUID =
            UUID.fromString("0000ffe1-0000-1000-8000-00805f9b34fb");
    private static final UUID CLIENT_CHARACTERISTIC_CONFIG_UUID =
            UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private static final long DIRECT_CONNECT_TIMEOUT_MS = 7000;
    private static final long UNFILTERED_SCAN_DELAY_MS = 5000;

    public interface Listener {
        void onPressed();
        void onReleased();
        void onStatus(String message);
        void onWarning(String message);
    }

    private final Context mContext;
    private final Listener mListener;
    private final String mDeviceAddress;
    private final Handler mMainHandler;

    private BluetoothGatt mGatt;
    private ScanCallback mScanCallback;
    private boolean mStarted;
    private boolean mConnected;
    private boolean mLastPressed;

    public Ypc21BlePttInput(Context context, String deviceAddress, Listener listener) {
        mContext = context.getApplicationContext();
        mDeviceAddress = deviceAddress;
        mListener = listener;
        mMainHandler = new Handler(Looper.getMainLooper());
    }

    public void start() {
        mMainHandler.post(() -> {
            if (mStarted) {
                return;
            }
            mStarted = true;
            mConnected = false;
            mLastPressed = false;

            if (!hasBluetoothConnectPermission()) {
                warn("YPC21 BLE PTT saknar BLUETOOTH_CONNECT-behörighet.");
                return;
            }

            BluetoothAdapter adapter = getBluetoothAdapter();
            if (adapter == null) {
                warn("YPC21 BLE PTT: Bluetooth-adapter saknas.");
                return;
            }

            try {
                if (!adapter.isEnabled()) {
                    warn("YPC21 BLE PTT: Bluetooth är avstängt.");
                    return;
                }

                status("YPC21 BLE PTT: ansluter direkt till " + mDeviceAddress);
                BluetoothDevice device = adapter.getRemoteDevice(mDeviceAddress);
                connect(device);

                mMainHandler.postDelayed(mDirectConnectTimeoutRunnable, DIRECT_CONNECT_TIMEOUT_MS);
            } catch (IllegalArgumentException | SecurityException e) {
                warn("YPC21 BLE PTT: direktanslutning misslyckades: " + e.getMessage());
                startScan(true);
            }
        });
    }

    public void stop() {
        mMainHandler.post(() -> {
            mStarted = false;
            mMainHandler.removeCallbacks(mDirectConnectTimeoutRunnable);
            mMainHandler.removeCallbacks(mUnfilteredScanRunnable);
            stopScan();
            closeGatt();
            emitReleasedIfNeeded();
        });
    }


    private void scheduleUnfilteredScan() {
        mMainHandler.postDelayed(mUnfilteredScanRunnable, UNFILTERED_SCAN_DELAY_MS);
    }

    private final Runnable mDirectConnectTimeoutRunnable = () -> {
        if (!mStarted || mConnected) {
            return;
        }

        status("YPC21 BLE PTT: direktanslutning timeout, skannar.");
        closeGatt();
        startScan(true);
        scheduleUnfilteredScan();
    };

    private final Runnable mUnfilteredScanRunnable = () -> {
        if (!mStarted || mConnected) {
            return;
        }

        status("YPC21 BLE PTT: byter till ofiltrerad scan.");
        startScan(false);
    };

    private BluetoothAdapter getBluetoothAdapter() {
        BluetoothManager manager =
                (BluetoothManager) mContext.getSystemService(Context.BLUETOOTH_SERVICE);
        return manager == null ? null : manager.getAdapter();
    }

    private void connect(BluetoothDevice device) {
        if (!hasBluetoothConnectPermission()) {
            warn("YPC21 BLE PTT saknar BLUETOOTH_CONNECT-behörighet.");
            return;
        }

        stopScan();
        closeGatt();

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                mGatt = device.connectGatt(mContext, false, mGattCallback, BluetoothDevice.TRANSPORT_LE);
            } else {
                mGatt = device.connectGatt(mContext, false, mGattCallback);
            }
            status("YPC21 BLE PTT: ansluter till " + device.getAddress());
        } catch (SecurityException e) {
            warn("YPC21 BLE PTT: connect nekades: " + e.getMessage());
        }
    }

    private void startScan(boolean filtered) {
        if (!hasBluetoothScanPermission()) {
            warn("YPC21 BLE PTT saknar BLE scan-behörighet.");
            return;
        }

        BluetoothAdapter adapter = getBluetoothAdapter();
        if (adapter == null) {
            warn("YPC21 BLE PTT: Bluetooth-adapter saknas.");
            return;
        }

        try {
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                warn("YPC21 BLE PTT: BLE scanner saknas.");
                return;
            }

            stopScan();

            mScanCallback = new ScanCallback() {
                @Override
                public void onScanResult(int callbackType, ScanResult result) {
                    handleScanResult(result);
                }

                @Override
                public void onBatchScanResults(List<ScanResult> results) {
                    for (ScanResult result : results) {
                        handleScanResult(result);
                    }
                }

                @Override
                public void onScanFailed(int errorCode) {
                    warn("YPC21 BLE PTT: scan misslyckades: " + errorCode);
                }
            };

            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();

            if (filtered) {
                ScanFilter filter = new ScanFilter.Builder()
                        .setServiceUuid(new ParcelUuid(YPC21_SERVICE_UUID))
                        .build();
                scanner.startScan(Collections.singletonList(filter), settings, mScanCallback);
                status("YPC21 BLE PTT: skannar filtrerat efter FFE0.");
            } else {
                scanner.startScan(mScanCallback);
                status("YPC21 BLE PTT: skannar ofiltrerat.");
            }
        } catch (SecurityException e) {
            warn("YPC21 BLE PTT: scan nekades: " + e.getMessage());
        }
    }

    private void stopScan() {
        BluetoothAdapter adapter = getBluetoothAdapter();
        if (adapter == null || mScanCallback == null) {
            mScanCallback = null;
            return;
        }

        try {
            BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
            if (scanner != null) {
                scanner.stopScan(mScanCallback);
            }
        } catch (SecurityException e) {
            Log.w(TAG, "YPC21 BLE PTT: stopScan nekades.", e);
        } finally {
            mScanCallback = null;
        }
    }

    private void handleScanResult(ScanResult result) {
        if (!mStarted || mConnected || result == null) {
            return;
        }

        try {
            BluetoothDevice device = result.getDevice();
            if (device == null) {
                return;
            }

            String address = device.getAddress();
            if (mDeviceAddress.equalsIgnoreCase(address) || advertisesYpc21Service(result)) {
                status("YPC21 BLE PTT: hittade kandidat " + address);
                connect(device);
            }
        } catch (SecurityException e) {
            warn("YPC21 BLE PTT: scan-resultat nekades: " + e.getMessage());
        }
    }

    private boolean advertisesYpc21Service(ScanResult result) {
        ScanRecord record = result.getScanRecord();
        if (record == null) {
            return false;
        }

        List<ParcelUuid> serviceUuids = record.getServiceUuids();
        return serviceUuids != null && serviceUuids.contains(new ParcelUuid(YPC21_SERVICE_UUID));
    }

    private final BluetoothGattCallback mGattCallback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            mMainHandler.post(() -> {
                if (!mStarted) {
                    closeGatt();
                    return;
                }

                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    mConnected = true;
                    status("YPC21 BLE PTT: ansluten.");
                    try {
                        gatt.discoverServices();
                    } catch (SecurityException e) {
                        warn("YPC21 BLE PTT: discoverServices nekades: " + e.getMessage());
                    }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    boolean wasConnected = mConnected;
                    mConnected = false;
                    closeGatt();
                    emitReleasedIfNeeded();

                    if (mStarted) {
                        status(wasConnected
                                ? "YPC21 BLE PTT: frånkopplad, skannar igen."
                                : "YPC21 BLE PTT: anslutning misslyckades, skannar.");
                        startScan(true);
                        scheduleUnfilteredScan();
                    }
                }
            });
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            mMainHandler.post(() -> subscribeToNotifications(gatt));
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt,
                                            BluetoothGattCharacteristic characteristic) {
            handleCharacteristicValue(characteristic.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt gatt,
                                            BluetoothGattCharacteristic characteristic,
                                            byte[] value) {
            handleCharacteristicValue(value);
        }
    };

    private void subscribeToNotifications(BluetoothGatt gatt) {
        if (!mStarted || !hasBluetoothConnectPermission()) {
            return;
        }

        try {
            BluetoothGattService service = gatt.getService(YPC21_SERVICE_UUID);
            if (service == null) {
                warn("YPC21 BLE PTT: FFE0-service saknas.");
                return;
            }

            BluetoothGattCharacteristic characteristic =
                    service.getCharacteristic(YPC21_CHARACTERISTIC_UUID);
            if (characteristic == null) {
                warn("YPC21 BLE PTT: FFE1-characteristic saknas.");
                return;
            }

            if (!gatt.setCharacteristicNotification(characteristic, true)) {
                warn("YPC21 BLE PTT: kunde inte aktivera notification lokalt.");
                return;
            }

            BluetoothGattDescriptor descriptor =
                    characteristic.getDescriptor(CLIENT_CHARACTERISTIC_CONFIG_UUID);
            if (descriptor == null) {
                warn("YPC21 BLE PTT: CCCD saknas.");
                return;
            }

            descriptor.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE);
            if (!gatt.writeDescriptor(descriptor)) {
                warn("YPC21 BLE PTT: kunde inte skriva CCCD.");
                return;
            }

            status("YPC21 BLE PTT: notification aktiverad.");
        } catch (SecurityException e) {
            warn("YPC21 BLE PTT: notification nekades: " + e.getMessage());
        }
    }

    private void handleCharacteristicValue(byte[] value) {
        if (!mStarted || value == null || value.length == 0) {
            return;
        }

        int first = value[0] & 0xff;
        if (first == 0x01) {
            emitPressed(true);
        } else if (first == 0x00) {
            emitPressed(false);
        } else {
            status("YPC21 BLE PTT: okänt notify-värde 0x" + Integer.toHexString(first));
        }
    }

    private void emitPressed(boolean pressed) {
        if (mLastPressed == pressed) {
            return;
        }

        mLastPressed = pressed;
        if (pressed) {
            mListener.onPressed();
        } else {
            mListener.onReleased();
        }
    }

    private void emitReleasedIfNeeded() {
        if (mLastPressed) {
            emitPressed(false);
        }
    }

    private void closeGatt() {
        BluetoothGatt oldGatt = mGatt;
        mGatt = null;
        mConnected = false;

        if (oldGatt == null) {
            return;
        }

        try {
            oldGatt.disconnect();
        } catch (SecurityException e) {
            Log.w(TAG, "YPC21 BLE PTT: disconnect nekades.", e);
        } catch (RuntimeException e) {
            Log.w(TAG, "YPC21 BLE PTT: disconnect misslyckades.", e);
        }

        try {
            oldGatt.close();
        } catch (RuntimeException e) {
            Log.w(TAG, "YPC21 BLE PTT: close misslyckades.", e);
        }
    }

    private boolean hasBluetoothConnectPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return true;
        }
        return hasPermission(Manifest.permission.BLUETOOTH_CONNECT);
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

    private boolean hasPermission(String permission) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        return mContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void status(String message) {
        Log.d(TAG, message);
        mListener.onStatus(message);
    }

    private void warn(String message) {
        Log.w(TAG, message);
        mListener.onWarning(message);
    }
}
