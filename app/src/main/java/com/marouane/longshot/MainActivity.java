package com.marouane.longshot;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad * 2, pad, pad);

        TextView help = new TextView(this);
        help.setTextSize(17);
        help.setText("1. Turn on LongShot in Accessibility settings.\n\n"
                + "2. Open the page or chat you want to capture.\n\n"
                + "3. Tap the floating LONG button. Tap STOP any time, "
                + "or wait until the bottom of the page.\n\n"
                + "Images are saved in Pictures/LongShot.");
        box.addView(help);

        Button open = new Button(this);
        open.setText("Open Accessibility settings");
        open.setOnClickListener(v ->
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        box.addView(open);
        setContentView(box);
    }
}
