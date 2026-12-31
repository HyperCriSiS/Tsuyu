package moe.shizuku.apicheck;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;

import rikka.shizuku.Shizuku;

/**
 * For the test on the emulator: calls every operation of the Tsuyu API against the target app and logs one line per
 * check with the tag "TsuyuApiCheck". Needs the Shizuku permission from Tsuyu and the APK of the target flavor at
 * files/target.apk. Started with "am start -n moe.shizuku.apicheck/.CheckActivity". With "--ez access true" it only
 * tells what access it has, with "--ez daemon true" it leaves a user service that outlives it, and "--ei code 2" sets
 * the code of its request. With "--ez cover true" it lays a window over the screen that lets taps through, as an app that
 * dims the screen does.
 */
public class CheckActivity extends Activity implements Checks.Output {

    private static final String TAG = "TsuyuApiCheck";

    static {
        Shizuku.addRequestPermissionResultListener((code, result) ->
                Log.i(TAG, "answer to request " + code + ": " + (result == PackageManager.PERMISSION_GRANTED ? "yes" : "no")));
    }

    private TextView text;
    private int passed;
    private int failed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        text = new TextView(this);
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(text);
        setContentView(scroll);
        // Android made the screen anew, as after a turn. The checks go on, and the request is still there.
        if (savedInstanceState != null) return;
        // A step only needs this app to run.
        if (getIntent().getBooleanExtra("idle", false)) return;
        if (getIntent().getBooleanExtra("cover", false)) cover();
        // Also while the service does not know this process yet, a moment after its start.
        if (!answers()) {
            note("Tsuyu is not running");
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            note("Asking Tsuyu for access. Allow it, then start this app again.");
            Shizuku.requestPermission(getIntent().getIntExtra("code", 1));
        } else {
            new Thread(() -> {
                new Checks(this, new File(getFilesDir(), "target.apk"), this)
                        .runAll(getIntent().getBooleanExtra("access", false), getIntent().getBooleanExtra("daemon", false));
                note("DONE passed=" + passed + " failed=" + failed);
            }).start();
        }
    }

    /** Stays until the process ends. */
    private void cover() {
        View view = new View(getApplicationContext());
        view.setBackgroundColor(0x40000000);
        getApplicationContext().getSystemService(WindowManager.class).addView(view, new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT));
    }

    /** Asking for the permission fails until the service knows this process. */
    private static boolean answers() {
        for (int i = 0; i < 10; i++) {
            try {
                if (Shizuku.pingBinder()) {
                    Shizuku.checkSelfPermission();
                    return true;
                }
            } catch (RuntimeException ignored) {
            }
            SystemClock.sleep(100);
        }
        return false;
    }

    @Override
    public void check(Checks.Group group, Checks.Status status, String line) {
        boolean ok = status != Checks.Status.FAILED;
        if (ok) passed++; else failed++;
        note((ok ? "PASS " : "FAIL ") + line);
    }

    @Override
    public void note(String line) {
        Log.i(TAG, line);
        runOnUiThread(() -> text.append(line + "\n"));
    }
}
