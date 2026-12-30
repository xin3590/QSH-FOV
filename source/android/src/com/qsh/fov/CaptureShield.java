package com.qsh.fov;

import android.view.View;

// 无黑块防录屏：给窗口 SurfaceControl 打 SurfaceFlinger 的 SKIP_SCREENSHOT 标志。
// 截屏/录屏时整个悬浮窗被直接跳过，下面的画面照常录，不会出现黑色矩形。
// Android 16 把相关 API 标成 blocked，普通反射拿不到，这里用进程内的
// HiddenApiLite（Unsafe 读 ART 方法表）调用，不依赖外部软件、不改系统设置。
public final class CaptureShield {
    public static String lastError = "";

    private CaptureShield() {}

    public static boolean supported() {
        return HiddenApiLite.isReady();
    }

    public static boolean setExcluded(View v, boolean on) {
        if (v == null) return false;
        String stage = "getViewRootImpl";
        try {
            Object vri;
            try {
                java.lang.reflect.Method getVRI = View.class.getMethod("getViewRootImpl");
                getVRI.setAccessible(true);
                vri = getVRI.invoke(v);
            } catch (Throwable t) {
                vri = HiddenApiLite.invoke(View.class, v, "getViewRootImpl");
            }
            if (vri == null) { lastError = "no ViewRootImpl"; return false; }

            stage = "getSurfaceControl";
            Object sc = null;
            try {
                java.lang.reflect.Method getSC = vri.getClass().getMethod("getSurfaceControl");
                getSC.setAccessible(true);
                sc = getSC.invoke(vri);
            } catch (Throwable ignored) {}
            if (sc == null) {
                sc = HiddenApiLite.invoke(vri.getClass(), vri, "getSurfaceControl");
            }
            if (sc == null) { lastError = "no SurfaceControl"; return false; }

            stage = "setSkipScreenshot";
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getDeclaredConstructor().newInstance();
            HiddenApiLite.invoke(txCls, tx, "setSkipScreenshot", sc, Boolean.valueOf(on));

            stage = "apply";
            java.lang.reflect.Method apply = txCls.getMethod("apply");
            apply.setAccessible(true);
            apply.invoke(tx);
            try {
                java.lang.reflect.Method close = txCls.getMethod("close");
                close.setAccessible(true);
                close.invoke(tx);
            } catch (Throwable ignored) {}
            lastError = "";
            return true;
        } catch (Throwable t) {
            lastError = stage + ": " + t;
            return false;
        }
    }
}
