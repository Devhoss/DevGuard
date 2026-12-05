package com.devhoss.devguard.profiles;

import static org.junit.Assert.assertEquals;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

import com.devhoss.devguard.R;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

/**
 * UI-level pin for seed-once semantics: first open seeds the templates, deleting every
 * profile leaves the list empty across a resume, and only the explicit Restore starter
 * profiles action brings them back.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class ProfilesActivityRestoreTest {

    private Context context;
    private ActivityController<ProfilesActivity> controller;
    private ProfilesActivity activity;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
        controller = Robolectric.buildActivity(ProfilesActivity.class)
                .create().start().resume();
        activity = controller.get();
    }

    @After
    public void tearDown() {
        controller.pause().stop().destroy();
        context.deleteDatabase(ProfileStore.DATABASE_NAME);
    }

    @Test
    public void deletingAllProfilesStaysDeletedUntilExplicitRestore() {
        LinearLayout list = activity.findViewById(R.id.profiles_list);
        assertEquals(3, list.getChildCount());

        ProfileStore store = new ProfileStore(context);
        for (Profile profile : store.listProfiles()) {
            store.deleteProfile(profile.id);
        }
        store.close();

        controller.pause().resume();
        assertEquals(0, list.getChildCount());
        View empty = activity.findViewById(R.id.profiles_empty);
        assertEquals(View.VISIBLE, empty.getVisibility());

        activity.findViewById(R.id.btn_restore_templates).performClick();

        assertEquals(3, list.getChildCount());
        assertEquals(View.GONE, empty.getVisibility());
    }
}
