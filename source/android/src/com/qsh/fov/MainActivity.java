package com.qsh.fov;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

// 纯壳：点桌面图标直接启动悬浮球（没有界面）。
public class MainActivity extends Activity {
    private boolean askedPermission = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Dbg.init(this);
        final Thread.UncaughtExceptionHandler old = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            public void uncaughtException(Thread t, Throwable e) {
                Dbg.log(getApplicationContext(), "CRASH " + t.getName() + ": " + android.util.Log.getStackTraceString(e));
                if (old != null) old.uncaughtException(t, e);
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Settings.canDrawOverlays(this)) {
            startAll(this);
            finish();
            return;
        }
        if (!askedPermission) {
            askedPermission = true;
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
                } catch (Exception e2) {
                    Toast.makeText(this, "请先授予悬浮窗权限", Toast.LENGTH_LONG).show();
                    finish();
                }
            }
        } else {
            Toast.makeText(this, "需要悬浮窗权限才能显示悬浮球", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    // 先把悬浮窗服务拉起来（毫秒级出现悬浮球），守护进程再在后台线程里 su 启动
    public static void startAll(final Context ctx) {
        try {
            Intent i = new Intent(ctx, OverlayService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i); else ctx.startService(i);
        } catch (Throwable t) {
            android.util.Log.e("QSH", "service start failed", t);
            Toast.makeText(ctx, "悬浮窗启动失败：" + t, Toast.LENGTH_LONG).show();
        }
        try {
            final Context app = ctx.getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    try { startDaemon(app); } catch (Throwable t) { Dbg.log(app, "daemon start failed: " + t); }
                }
            }, "qsh-daemon").start();
        } catch (Throwable t) {
            Dbg.log(ctx, "daemon thread failed: " + t);
        }
    }

    // 把内置的 qsh_fovd 解压到私有目录，再用 su 拷贝到 /data/local/tmp 并启动
    public static void startDaemon(Context ctx) {
        try {
            File f = new File(ctx.getFilesDir(), "qsh_fovd");
            InputStream in = ctx.getAssets().open("qsh_fovd");
            FileOutputStream out = new FileOutputStream(f);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
            f.setExecutable(true, false);
            String cmd = "kill $(pidof qsh_fovd) 2>/dev/null; "
                    + "cp '" + f.getAbsolutePath() + "' /data/local/tmp/qsh_fovd; "
                    + "chmod 777 /data/local/tmp/qsh_fovd; "
                    + "/data/local/tmp/qsh_fovd";
            Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        } catch (Exception e) {
            android.util.Log.e("QSH", "daemon start failed", e);
        }
    }
}
