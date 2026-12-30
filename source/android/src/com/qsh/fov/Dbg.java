package com.qsh.fov;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.LinkedBlockingQueue;

// 运行日志：异步写 Download/DSH-Go/qsh_fov_<时间>.log。
// 所有磁盘/MediaStore 操作都在后台线程，主线程只入队，启动时不卡。
public final class Dbg {
    private static final LinkedBlockingQueue<String> Q = new LinkedBlockingQueue<String>();
    private static Context app;
    private static Uri uri;
    private static File file;
    private static boolean inited;

    private Dbg() {}

    public static synchronized void init(Context c) {
        if (inited) return;
        inited = true;
        app = c.getApplicationContext();
        Thread t = new Thread(new Runnable() {
            public void run() { worker(); }
        }, "qsh-dbg");
        t.setDaemon(true);
        t.start();
        log(c, "==== session start sdk=" + Build.VERSION.SDK_INT + " ====");
    }

    public static void log(Context c, String msg) {
        if (!inited) init(c);
        android.util.Log.i("QSH", msg);
        Q.offer(new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date()) + " " + msg + "\n");
    }

    private static void worker() {
        try { openSink(); } catch (Throwable ignored) {}
        for (;;) {
            String line;
            try { line = Q.take(); } catch (Throwable t) { continue; }
            try {
                OutputStream os;
                if (uri != null) os = app.getContentResolver().openOutputStream(uri, "wa");
                else if (file != null) os = new FileOutputStream(file, true);
                else continue;
                os.write(line.getBytes("UTF-8"));
                os.close();
            } catch (Throwable t) {
                android.util.Log.w("QSH", "dbg write failed: " + t);
            }
        }
    }

    private static void openSink() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                String name = "qsh_fov_" + new SimpleDateFormat("MMdd_HHmmss", Locale.US).format(new Date()) + ".log";
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DSH-Go");
                uri = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            }
        } catch (Throwable ignored) {}
        if (uri == null) {
            try {
                File d = app.getExternalFilesDir(null);
                if (d != null) file = new File(d, "qsh_fov.log");
            } catch (Throwable ignored) {}
        }
    }
}
