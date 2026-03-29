package se.lublin.mumla.service;// package se.lublin.mumla.accessibility;  // <-- sett korrekt package

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.os.PowerManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import se.lublin.mumla.Settings;

public class PttKeyAccessibilityService extends AccessibilityService {

    private PowerManager.WakeLock pttWl;
    private int pttKeyCode;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            setServiceInfo(info);
        }
        pttKeyCode = Settings.getInstance(this).getPushToTalkKey();
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        pttWl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mumla:ptt");
        pttWl.setReferenceCounted(false);
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        pttKeyCode = Settings.getInstance(this).getPushToTalkKey();
        final boolean isPtt = event.getKeyCode() == pttKeyCode;
        if (!isPtt) return false;

        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            // Keep CPU on while user holds the PTT
            if (pttWl != null && !pttWl.isHeld()) pttWl.acquire(60_000); // safety timeout 60s
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            if (pttWl != null && pttWl.isHeld()) pttWl.release();
            return true;
        }
        return false;
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { /* ikke brukt */ }
    @Override public void onInterrupt() { /* ikke brukt */ }
}
