package se.lublin.mumla.preference;

import static java.util.Objects.requireNonNull;
import static se.lublin.mumla.Settings.DEFAULT_ECHO_CANCELLATION_METHOD;
import static se.lublin.mumla.Settings.PREF_ECHO_CANCELLATION_METHOD;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.app.AlertDialog;
import android.content.pm.PackageManager;
import android.content.SharedPreferences;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.audiofx.AcousticEchoCanceler;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.ContextCompat;
import androidx.preference.CheckBoxPreference;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceScreen;
import androidx.preference.PreferenceManager;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import se.lublin.mumla.R;
import se.lublin.mumla.Settings;
import se.lublin.mumla.ptt.Ypc21BlePttScanner;

public class AudioSettingsFragment extends MumlaPreferenceFragment {
    private static final long BLE_PTT_SCAN_DURATION_MS = 8000;

    private CheckBoxPreference mBlePttPreference;
    private EditTextPreference mBlePttAddressPreference;
    private Preference mBlePttFindPreference;
    private ActivityResultLauncher<String[]> mBlePttPermissionLauncher;

    private boolean mStartBlePttScanAfterPermission;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private final Map<String, BlePttDeviceChoice> mBlePttScanChoices =
            new LinkedHashMap<>();
    private ArrayAdapter<String> mBlePttScanAdapter;
    private TextView mBlePttScanStatusView;
    private ListView mBlePttScanListView;
    private Ypc21BlePttScanner mBlePttScanner;
    private AlertDialog mBlePttScanDialog;

    private final Runnable mBlePttScanTimeoutRunnable = this::finishBlePttScan;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        mBlePttPermissionLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), result -> {
                    if (hasBlePttPermissions()) {
                        if (mStartBlePttScanAfterPermission) {
                            mStartBlePttScanAfterPermission = false;
                            startBlePttScan();
                        } else if (mBlePttPreference != null) {
                            mBlePttPreference.setChecked(true);
                        }
                    } else {
                        mStartBlePttScanAfterPermission = false;
                        Toast.makeText(requireContext(),
                                R.string.blePttPermissionsRequired,
                                Toast.LENGTH_LONG).show();
                    }
                });

        setPreferencesFromResource(R.xml.settings_audio, rootKey);

        ListPreference inputPreference = getPreferenceScreen().findPreference(Settings.PREF_INPUT_METHOD);
        requireNonNull(inputPreference).setOnPreferenceChangeListener((preference, newValue) -> {
            updateAudioDependents(getPreferenceScreen(), (String) newValue);
            return true;
        });

        mBlePttPreference = getPreferenceScreen().findPreference(Settings.PREF_BLE_PTT_ENABLED);
        requireNonNull(mBlePttPreference);
        if (mBlePttPreference.isChecked() && !hasBlePttPermissions()) {
            mBlePttPreference.setChecked(false);
        }
        mBlePttPreference.setOnPreferenceChangeListener((preference, newValue) -> {
            boolean enabled = Boolean.TRUE.equals(newValue);
            if (!enabled || hasBlePttPermissions()) {
                return true;
            }

            requestBlePttPermissions();
            return false;
        });

        mBlePttAddressPreference = getPreferenceScreen().findPreference(Settings.PREF_BLE_PTT_ADDRESS);
        requireNonNull(mBlePttAddressPreference);

        mBlePttFindPreference = getPreferenceScreen().findPreference(Settings.PREF_BLE_PTT_FIND);
        requireNonNull(mBlePttFindPreference);
        mBlePttFindPreference.setOnPreferenceClickListener(preference -> {
            if (!hasBlePttPermissions()) {
                mStartBlePttScanAfterPermission = true;
                requestBlePttPermissions();
                return true;
            }

            startBlePttScan();
            return true;
        });

        // Scan each bitrate and determine if the device supports it
        ListPreference inputQualityPreference = getPreferenceScreen().findPreference(Settings.PREF_INPUT_RATE);
        String[] bitrateNames = new String[requireNonNull(inputQualityPreference).getEntryValues().length];
        for (int x = 0; x < bitrateNames.length; x++) {
            int bitrate = Integer.parseInt(inputQualityPreference.getEntryValues()[x].toString());
            boolean supported = AudioRecord.getMinBufferSize(bitrate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT) > 0;
            bitrateNames[x] = bitrate + "Hz" + (supported ? "" : " (unsupported)");
        }
        inputQualityPreference.setEntries(bitrateNames);

        ListPreference echoCancellationPref = findPreference(PREF_ECHO_CANCELLATION_METHOD);
        if (echoCancellationPref != null) {
            if (!AcousticEchoCanceler.isAvailable()) {
                // android.media.audiofx.AcousticEchoCanceler is unavailable
                removeListEntry(echoCancellationPref, "system");
            }
            // Fallback to default ("none") if unset, or current value is no longer available
            String current = echoCancellationPref.getValue();
            if (current == null || !Arrays.asList(echoCancellationPref.getEntryValues()).contains(current)) {
                echoCancellationPref.setValue(DEFAULT_ECHO_CANCELLATION_METHOD);
            }
        }

        updateAudioDependents(getPreferenceScreen(), inputPreference.getValue());
    }

    @Override
    public void onDestroy() {
        stopBlePttScan();
        super.onDestroy();
    }

    private void startBlePttScan() {
        stopBlePttScan();
        mBlePttScanChoices.clear();

        String currentAddress = getCurrentBlePttAddress();
        if (!currentAddress.isEmpty()) {
            addOrUpdateBlePttScanChoice(new BlePttDeviceChoice(
                    getString(R.string.blePttCurrentDevice),
                    currentAddress,
                    true));
        }

        mBlePttScanAdapter = new ArrayAdapter<>(
                requireContext(),
                android.R.layout.simple_list_item_1,
                getBlePttScanLabels());

        int padding = (int) (24 * getResources().getDisplayMetrics().density);

        mBlePttScanStatusView = new TextView(requireContext());
        mBlePttScanStatusView.setPadding(padding, 0, padding, padding / 2);
        mBlePttScanStatusView.setText(R.string.blePttScanMessage);

        mBlePttScanListView = new ListView(requireContext());
        mBlePttScanListView.setAdapter(mBlePttScanAdapter);
        mBlePttScanListView.setOnItemClickListener((parent, view, position, id) -> {
            List<BlePttDeviceChoice> choices = new ArrayList<>(mBlePttScanChoices.values());
            if (position >= 0 && position < choices.size()) {
                selectBlePttChoice(choices.get(position));
            }
        });

        LinearLayout layout = new LinearLayout(requireContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.addView(mBlePttScanStatusView);
        layout.addView(mBlePttScanListView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        mBlePttScanDialog = new AlertDialog.Builder(requireContext())
                .setTitle(R.string.blePttScanTitle)
                .setView(layout)
                .setNegativeButton(android.R.string.cancel, (dialog, which) -> stopBlePttScan())
                .show();

        refreshBlePttScanDialog();

        mBlePttScanner = new Ypc21BlePttScanner(requireContext(), new Ypc21BlePttScanner.Listener() {
            @Override
            public void onCandidate(Ypc21BlePttScanner.Candidate candidate) {
                String currentAddress = getCurrentBlePttAddress();
                addOrUpdateBlePttScanChoice(new BlePttDeviceChoice(
                        candidate.name,
                        candidate.address,
                        candidate.address.equalsIgnoreCase(currentAddress)));
                refreshBlePttScanDialog();
            }

            @Override
            public void onScanFailed() {
                Toast.makeText(requireContext(), R.string.blePttScanFailed, Toast.LENGTH_LONG).show();
                stopBlePttScan();
            }
        });
        mBlePttScanner.start();
        mHandler.postDelayed(mBlePttScanTimeoutRunnable, BLE_PTT_SCAN_DURATION_MS);
    }


    private void finishBlePttScan() {
        stopBlePttScannerOnly();

        if (mBlePttScanChoices.isEmpty()) {
            dismissBlePttScanDialog();
            Toast.makeText(requireContext(), R.string.blePttScanNoDevices, Toast.LENGTH_LONG).show();
            return;
        }

        if (mBlePttScanDialog != null) {
            mBlePttScanDialog.setTitle(R.string.blePttSelectTitle);
        }
        if (mBlePttScanStatusView != null) {
            mBlePttScanStatusView.setText(R.string.blePttSelectMessage);
        }
    }


    private String getCurrentBlePttAddress() {
        SharedPreferences preferences =
                PreferenceManager.getDefaultSharedPreferences(requireContext());
        String address = preferences.getString(Settings.PREF_BLE_PTT_ADDRESS, "");

        if ((address == null || address.trim().isEmpty()) && mBlePttAddressPreference != null) {
            address = mBlePttAddressPreference.getText();
        }

        if (address == null) {
            return "";
        }

        address = address.trim();
        return BluetoothAdapter.checkBluetoothAddress(address) ? address : "";
    }


    private void addOrUpdateBlePttScanChoice(BlePttDeviceChoice choice) {
        mBlePttScanChoices.put(choice.address.toUpperCase(), choice);
    }

    private List<String> getBlePttScanLabels() {
        List<String> labels = new ArrayList<>();
        for (BlePttDeviceChoice choice : mBlePttScanChoices.values()) {
            labels.add(getBlePttChoiceLabel(choice));
        }
        return labels;
    }

    private void refreshBlePttScanDialog() {
        if (mBlePttScanAdapter == null) {
            return;
        }

        mBlePttScanAdapter.clear();
        mBlePttScanAdapter.addAll(getBlePttScanLabels());
        mBlePttScanAdapter.notifyDataSetChanged();

        if (mBlePttScanListView != null) {
            mBlePttScanListView.setVisibility(
                    mBlePttScanChoices.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }


    private String getBlePttChoiceLabel(BlePttDeviceChoice choice) {
        String name = choice.name == null || choice.name.trim().isEmpty()
                ? getString(R.string.blePttUnknownDevice)
                : choice.name.trim();
        if (choice.current) {
            name += " (" + getString(R.string.blePttCurrentMarker) + ")";
        }
        return name + "\n" + choice.address;
    }

    private void selectBlePttChoice(BlePttDeviceChoice choice) {
        mBlePttAddressPreference.setText(choice.address);
        Toast.makeText(requireContext(),
                getString(R.string.blePttSelected, choice.address),
                Toast.LENGTH_LONG).show();
        stopBlePttScan();
    }

    private void stopBlePttScan() {
        stopBlePttScannerOnly();
        dismissBlePttScanDialog();
        mBlePttScanChoices.clear();
        mBlePttScanAdapter = null;
        mBlePttScanStatusView = null;
        mBlePttScanListView = null;
    }


    private static class BlePttDeviceChoice {
        final String name;
        final String address;
        final boolean current;

        BlePttDeviceChoice(String name, String address, boolean current) {
            this.name = name;
            this.address = address;
            this.current = current;
        }
    }

    private void stopBlePttScannerOnly() {
        mHandler.removeCallbacks(mBlePttScanTimeoutRunnable);
        if (mBlePttScanner != null) {
            mBlePttScanner.stop();
            mBlePttScanner = null;
        }
    }

    private void dismissBlePttScanDialog() {
        if (mBlePttScanDialog != null) {
            AlertDialog dialog = mBlePttScanDialog;
            mBlePttScanDialog = null;
            dialog.dismiss();
        }
    }

    private boolean hasBlePttPermissions() {
        for (String permission : getRequiredBlePttPermissions()) {
            if (ContextCompat.checkSelfPermission(requireContext(), permission)
                    != PackageManager.PERMISSION_GRANTED) {
                return false;
            }
        }
        return true;
    }

    private void requestBlePttPermissions() {
        mBlePttPermissionLauncher.launch(getRequiredBlePttPermissions());
    }

    private static String[] getRequiredBlePttPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[] {
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT
            };
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return new String[] {
                    Manifest.permission.ACCESS_FINE_LOCATION
            };
        }

        return new String[0];
    }

    private void removeListEntry(ListPreference pref, String valueToRemove) {
        List<CharSequence> entries = new ArrayList<>(Arrays.asList(pref.getEntries()));
        List<CharSequence> values = new ArrayList<>(Arrays.asList(pref.getEntryValues()));
        for (int i = 0; i < values.size(); i++) {
            if (values.get(i).toString().equals(valueToRemove)) {
                entries.remove(i);
                values.remove(i);
            }
        }
        pref.setEntries(entries.toArray(new CharSequence[0]));
        pref.setEntryValues(values.toArray(new CharSequence[0]));
    }

    private static void updateAudioDependents(PreferenceScreen screen, String inputMethod) {
        PreferenceCategory pttCategory = screen.findPreference("ptt_settings");
        PreferenceCategory vadCategory = screen.findPreference("vad_settings");
        requireNonNull(pttCategory).setEnabled(Settings.ARRAY_INPUT_METHOD_PTT.equals(inputMethod));
        requireNonNull(vadCategory).setEnabled(Settings.ARRAY_INPUT_METHOD_VOICE.equals(inputMethod));
    }
}
