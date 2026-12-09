package com.devhoss.devguard;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The last profile the user explicitly chose on Home, stored as an ID in the existing
 * devguard_state file. A profile is always resolved from ProfileStore, never copied here.
 */
public final class ProfileSelection {

    static final String PREF_KEY = "selected_profile_id";
    private static final String PREFS = "devguard_state";

    private ProfileSelection() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String load(Context context) {
        return prefs(context).getString(PREF_KEY, null);
    }

    public static void save(Context context, String profileId) {
        prefs(context).edit().putString(PREF_KEY, profileId).apply();
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(PREF_KEY).apply();
    }
}
