package de.danoeh.antennapod.activity;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import androidx.annotation.NonNull;
import androidx.preference.PreferenceManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.danoeh.antennapod.R;
import de.danoeh.antennapod.profanity.ProfanityStore;

/**
 * Asks once to exempt the app from battery optimizations,
 * so that downloaded episodes can be processed in the background without interruptions.
 */
public class ProfanityBatteryPrompt {
    private static final String PREF_ASKED = "prefProfanityBatteryAsked";

    private ProfanityBatteryPrompt() {
    }

    public static void showIfNeeded(@NonNull Activity activity) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        PowerManager powerManager = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
        if (!ProfanityStore.isEnabled(activity) || prefs.getBoolean(PREF_ASKED, false) || powerManager == null
                || powerManager.isIgnoringBatteryOptimizations(activity.getPackageName())) {
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.profanity_battery_title)
                .setMessage(R.string.profanity_battery_message)
                .setPositiveButton(R.string.profanity_battery_allow, (dialog, which) -> {
                    prefs.edit().putBoolean(PREF_ASKED, true).apply();
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                Uri.parse("package:" + activity.getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        activity.startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                    }
                })
                .setNegativeButton(R.string.profanity_battery_decline, (dialog, which) ->
                        prefs.edit().putBoolean(PREF_ASKED, true).apply())
                .show();
    }
}
