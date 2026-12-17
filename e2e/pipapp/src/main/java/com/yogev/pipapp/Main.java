package com.yogev.pipapp;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

/** Launch with --ez pip true to go picture-in-picture right away. */
public class Main extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView t = new TextView(this);
        t.setText("PIPTEST");
        t.setTextSize(40);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.rgb(200, 0, 120));
        setContentView(t);
        if (getIntent().getBooleanExtra("pip", false))
            t.post(() -> enterPictureInPictureMode(new PictureInPictureParams.Builder().build()));
    }
}
