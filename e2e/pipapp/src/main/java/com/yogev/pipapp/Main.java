package com.yogev.pipapp;

import android.app.Activity;
import android.app.PictureInPictureParams;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.TextView;

/** Launch with --ez pip true to go picture-in-picture right away, or --ez notify true to post a notification. */
public class Main extends Activity {
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        TextView t = new TextView(this);
        t.setText("PIPTEST");
        t.setTextSize(40);
        t.setGravity(Gravity.CENTER);
        t.setBackgroundColor(Color.rgb(200, 0, 120));
        setContentView(t);
        if (notify(getIntent())) return;
        if (getIntent().getBooleanExtra("pip", false))
            t.post(() -> enterPictureInPictureMode(new PictureInPictureParams.Builder().build()));
    }

    /** Also when it's already running (am start reuses the activity). */
    @Override protected void onNewIntent(android.content.Intent i) {
        super.onNewIntent(i);
        notify(i);
    }

    private boolean notify(android.content.Intent i) {
        if (i.getBooleanExtra("notify", false)) {
            android.app.NotificationManager nm = getSystemService(android.app.NotificationManager.class);
            nm.createNotificationChannel(new android.app.NotificationChannel("chat", "Chat", android.app.NotificationManager.IMPORTANCE_HIGH));
            nm.notify(1, new android.app.Notification.Builder(this, "chat")
                .setSmallIcon(android.R.drawable.sym_action_chat).setContentTitle("PIPTEST message").setContentText("hello").build());
            finish();
            return true;
        }
        return false;
    }
}
