package com.marouane.longshot;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityManager;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.activity.EdgeToEdge;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.util.List;

/**
 * Onboarding screen. It shows whether the accessibility service is on and what to do next,
 * and refreshes whenever the user comes back from Settings.
 */
public class MainActivity extends AppCompatActivity {

    private static final int[] STEP_TITLES = {
        R.string.step_1_title, R.string.step_2_title, R.string.step_3_title
    };
    private static final int[] STEP_DETAILS = {
        R.string.step_1_detail_off, R.string.step_2_detail, R.string.step_3_detail
    };

    private View statusDot;
    private TextView status;
    private TextView headline;
    private TextView lede;
    private TextView error;
    private View primary;
    private View secondary;
    private ViewGroup steps;

    @Override
    protected void onCreate(Bundle state) {
        EdgeToEdge.enable(this);
        super.onCreate(state);
        setContentView(R.layout.activity_main);

        View scroll = findViewById(R.id.scroll);
        ViewCompat.setOnApplyWindowInsetsListener(scroll, (v, windowInsets) -> {
            Insets bars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        statusDot = findViewById(R.id.statusDot);
        status = findViewById(R.id.status);
        headline = findViewById(R.id.headline);
        lede = findViewById(R.id.lede);
        error = findViewById(R.id.error);
        primary = findViewById(R.id.primary);
        secondary = findViewById(R.id.secondary);
        steps = findViewById(R.id.steps);

        LayoutInflater inflater = LayoutInflater.from(this);
        for (int i = 0; i < STEP_TITLES.length; i++) {
            View row = inflater.inflate(R.layout.item_step, steps, false);
            ((TextView) row.findViewById(R.id.stepNumber)).setText(String.valueOf(i + 1));
            ((TextView) row.findViewById(R.id.stepTitle)).setText(STEP_TITLES[i]);
            steps.addView(row);
        }

        primary.setOnClickListener(v -> openAccessibilitySettings());
        secondary.setOnClickListener(v -> openAccessibilitySettings());
        findViewById(R.id.appInfo).setOnClickListener(v -> openAppInfo());
        ((TextView) findViewById(R.id.version)).setText(getString(R.string.version, versionName()));
    }

    @Override
    protected void onResume() {
        super.onResume();
        render(isServiceEnabled());
    }

    /** Package-private so the UI test can show both states. */
    void render(boolean on) {
        error.setVisibility(View.GONE);
        statusDot.setActivated(on);
        status.setText(on ? R.string.status_on : R.string.status_off);
        status.setTextColor(getColor(on ? R.color.accent : R.color.text_muted));
        headline.setText(on ? R.string.headline_on : R.string.headline_off);
        lede.setText(on ? R.string.lede_on : R.string.lede_off);
        primary.setVisibility(on ? View.GONE : View.VISIBLE);
        secondary.setVisibility(on ? View.VISIBLE : View.GONE);

        // Step 1 is a task until the service is on, then it becomes a check mark.
        View first = steps.getChildAt(0);
        first.findViewById(R.id.stepNumber).setVisibility(on ? View.GONE : View.VISIBLE);
        first.findViewById(R.id.stepDone).setVisibility(on ? View.VISIBLE : View.GONE);
        ((TextView) first.findViewById(R.id.stepDetail))
                .setText(on ? R.string.step_1_detail_on : STEP_DETAILS[0]);
        first.setContentDescription(on
                ? getString(R.string.step_done) + ". " + getString(R.string.step_1_title)
                : null);
        for (int i = 1; i < STEP_DETAILS.length; i++) {
            ((TextView) steps.getChildAt(i).findViewById(R.id.stepDetail)).setText(STEP_DETAILS[i]);
        }
    }

    private boolean isServiceEnabled() {
        AccessibilityManager manager = getSystemService(AccessibilityManager.class);
        if (manager == null) return false;
        List<AccessibilityServiceInfo> enabled =
                manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
        for (AccessibilityServiceInfo info : enabled) {
            ServiceInfo service = info.getResolveInfo().serviceInfo;
            if (getPackageName().equals(service.packageName)
                    && CaptureService.class.getName().equals(service.name)) {
                return true;
            }
        }
        return false;
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            error.setVisibility(View.GONE);
        } catch (ActivityNotFoundException e) {
            showError();
        }
    }

    private void openAppInfo() {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            showError();
        }
    }

    private void showError() {
        error.setText(R.string.error_settings);
        error.setVisibility(View.VISIBLE);
    }

    private String versionName() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }
}
