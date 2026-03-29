/*
 * Copyright (C) 2014 Andrew Comminos
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package se.lublin.mumla.service;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Intent;
import android.os.PowerManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import se.lublin.mumla.Settings;
import se.lublin.mumla.service.ipc.TalkBroadcastReceiver;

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
            sendTalkBroadcast(TalkBroadcastReceiver.TALK_STATUS_ON);
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_UP) {
            sendTalkBroadcast(TalkBroadcastReceiver.TALK_STATUS_OFF);
            if (pttWl != null && pttWl.isHeld()) pttWl.release();
            return true;
        }
        return false;
    }

    private void sendTalkBroadcast(String status) {
        Intent intent = new Intent(TalkBroadcastReceiver.BROADCAST_TALK);
        intent.setPackage(getPackageName());
        intent.putExtra(TalkBroadcastReceiver.EXTRA_TALK_STATUS, status);
        sendBroadcast(intent);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent e) { /* Not in use */ }
    @Override public void onInterrupt() { /* Not in use */ }
}
