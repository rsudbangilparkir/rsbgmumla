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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Bridges vendor/media hardware key broadcasts into the app's canonical PTT broadcast flow.
 */
public class HardwareButtonReceiver extends BroadcastReceiver {
    private static final Set<String> DOWN_ACTIONS = new HashSet<>(Arrays.asList(
            "com.sonim.intent.action.PTT_KEY_DOWN",
            "com.runbo.ptt.key.down",
            "com.elektrobit.pttbutton.PTTBUTTON_DOWN"
    ));

    private static final Set<String> UP_ACTIONS = new HashSet<>(Arrays.asList(
            "com.sonim.intent.action.PTT_KEY_UP",
            "com.runbo.ptt.key.up",
            "com.elektrobit.pttbutton.PTTBUTTON_UP"
    ));

    private static final Set<String> TOGGLE_ACTIONS = new HashSet<>(Arrays.asList(
            "com.motorola.intent.action.CRITICAL_COMMUNICATION_CONTROL_KEY",
            "com.honeywell.intent.action.AUDIO_PTT_STATE_CHANGE",
            "com.ruggear.intent.action.PTT.CHANNEL.next",
            "com.ruggear.intent.action.PTT.CHANNEL.prev",
            "com.kodiak.intent.action.PTT_BUTTON",
            "com.apollo.intent.action.PTT_BUTTON",
            "com.kyocera.intent.action.PTT_BUTTON",
            "com.samsung.android.knox.intent.action.HARD_KEY_PRESS",
            "com.symbol.button.L2",
            "com.symbol.button.R2"
    ));

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (action == null) {
            return;
        }

        String status = null;
        if (DOWN_ACTIONS.contains(action)) {
            status = TalkBroadcastReceiver.TALK_STATUS_DOWN;
        } else if (UP_ACTIONS.contains(action)) {
            status = TalkBroadcastReceiver.TALK_STATUS_UP;
        } else if (TOGGLE_ACTIONS.contains(action)) {
            status = TalkBroadcastReceiver.TALK_STATUS_TOGGLE;
        } else if (Intent.ACTION_MEDIA_BUTTON.equals(action)) {
            KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
            if (event == null) {
                return;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                status = TalkBroadcastReceiver.TALK_STATUS_DOWN;
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                status = TalkBroadcastReceiver.TALK_STATUS_UP;
            }
        }

        if (status == null) {
            return;
        }

        Intent talkIntent = new Intent(TalkBroadcastReceiver.BROADCAST_TALK);
        talkIntent.setPackage(context.getPackageName());
        talkIntent.putExtra(TalkBroadcastReceiver.EXTRA_TALK_STATUS, status);
        context.sendBroadcast(talkIntent);
    }
}
