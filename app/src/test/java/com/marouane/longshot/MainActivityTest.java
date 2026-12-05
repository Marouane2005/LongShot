package com.marouane.longshot;

import static org.junit.Assert.assertEquals;

import android.view.View;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;

/** Inflates the onboarding screen and checks both service states. */
@RunWith(RobolectricTestRunner.class)
public class MainActivityTest {

    private static String text(MainActivity a, int id) {
        return ((TextView) a.findViewById(id)).getText().toString();
    }

    @Test
    public void serviceOffShowsPrimaryAction() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        assertEquals(a.getString(R.string.headline_off), text(a, R.id.headline));
        assertEquals(a.getString(R.string.status_off), text(a, R.id.status));
        assertEquals(View.VISIBLE, a.findViewById(R.id.primary).getVisibility());
        assertEquals(View.GONE, a.findViewById(R.id.secondary).getVisibility());
        assertEquals(View.GONE, a.findViewById(R.id.error).getVisibility());
        assertEquals(View.VISIBLE, a.findViewById(R.id.stepNumber).getVisibility());
    }

    @Test
    public void serviceOnMarksFirstStepDone() {
        MainActivity a = Robolectric.buildActivity(MainActivity.class).setup().get();
        a.render(true);
        assertEquals(a.getString(R.string.headline_on), text(a, R.id.headline));
        assertEquals(a.getString(R.string.status_on), text(a, R.id.status));
        assertEquals(View.GONE, a.findViewById(R.id.primary).getVisibility());
        assertEquals(View.VISIBLE, a.findViewById(R.id.secondary).getVisibility());
        assertEquals(View.VISIBLE, a.findViewById(R.id.stepDone).getVisibility());
    }
}
