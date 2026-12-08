package com.alonmeller.slil;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Placeholder while the build pipeline is being checked. */
public class MainActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView t = new TextView(this);
        t.setText("Slil");
        setContentView(t);
    }
}
