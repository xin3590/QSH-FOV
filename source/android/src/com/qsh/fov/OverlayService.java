package com.qsh.fov;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.animation.ObjectAnimator;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

public class OverlayService extends Service {

    private WindowManager wm;
    private View ball;
    private LinearLayout panel;
    private WindowManager.LayoutParams ballLp;
    private WindowManager.LayoutParams panelLp;
    private boolean panelAttached = false;
    private TextView valueText;
    private TextView statusPill;
    private SeekBar seek;
    private Switch sw;
    private Button detectBtn;
    private Button writeBtn;
    private Button segWrite;
    private Button segDetect;
    private DialView dial;
    private WebView web;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private int bPage = 0;   // B版页面：0=横向悬浮条 1=设置页
    private int cPage = 0;   // C版页面：0=圆形转盘 1=设置页
    private int ballStyle = 0;  // 0 暗夜环 1 极简 2 点光 3 暗紫
    private int animStyle = 1;  // 0 无 1 轻快 2 弹簧 3 流光
    private ObjectAnimator ballPulse;
    private int mode = 0;   // 位掩码：bit0=写FOV，bit1=检测日志
    private int scheme = 0; // 0=仅第三人称，1=旧版全局
    private String detectStatus = "";
    private int fov = 101;
    private int gmin = 30;
    private int gmax = 80;
    private boolean syncing = false;
    private boolean secure = false;   // 防录制 / 防截屏（SKIP_SCREENSHOT，无黑块）
    private boolean shieldFallback = false;
    private boolean webReady = false;
    private boolean lastWriteOn = false;
    private String panelHtmlCache;

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            Dbg.init(this);
            Dbg.log(this, "OverlayService.onCreate canDraw=" + Settings.canDrawOverlays(this));
            wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
            loadCfg();
            Dbg.log(this, "BUILD 2.6.8 detectui");
            Dbg.log(this, "cfg mode=" + mode);
            lastWriteOn = (mode & 1) != 0;
            android.content.SharedPreferences sp = getSharedPreferences("qsh", MODE_PRIVATE);
            ballStyle = sp.getInt("ball", 0);
            animStyle = sp.getInt("anim", 1);
            if (!sp.contains("secureInit21")) {
                // v2.1 起默认开启防录制/防截屏；老配置里没有这个标记就强制开一次
                secure = true;
                sp.edit().putBoolean("secure", true).putBoolean("secureInit21", true).apply();
            } else {
                secure = sp.getBoolean("secure", true);
            }
            startAsForeground();
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "未获得悬浮窗权限", Toast.LENGTH_LONG).show();
                stopSelf();
                return;
            }
            addBall();
            Dbg.log(this, "OverlayService ready");
            // 后台提前把面板搭好（含 WebView 加载），第一次点球即可秒开
            uiHandler.postDelayed(new Runnable() {
                public void run() {
                    if (panel == null && !panelAttached) preloadPanel();
                }
            }, 250);
        } catch (Throwable t) {
            android.util.Log.e("QSH", "overlay start failed", t);
            Dbg.log(this, "onCreate FAILED: " + android.util.Log.getStackTraceString(t));
            Toast.makeText(this, "悬浮窗启动失败：" + t, Toast.LENGTH_LONG).show();
            stopSelf();
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void startAsForeground() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Notification.Builder nb;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("qshfov", "QSH广角", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
            nb = new Notification.Builder(this, "qshfov");
        } else {
            nb = new Notification.Builder(this);
        }
        nb.setSmallIcon(android.R.drawable.ic_menu_edit).setContentTitle("QSH 广角").setContentText("悬浮球运行中");
        startForeground(1, nb.build());
    }

    private File cfgFile() {
        File d = getExternalFilesDir(null);
        if (d != null) {
            if (!d.exists()) d.mkdirs();
            return new File(d, "qsh_fov.cfg");
        }
        return new File(getFilesDir(), "qsh_fov.cfg");
    }

    private File logFile() {
        File d = getExternalFilesDir(null);
        if (d != null) {
            if (!d.exists()) d.mkdirs();
            return new File(d, "qsh_fov_detect.csv");
        }
        return new File(getFilesDir(), "qsh_fov_detect.csv");
    }

    private void loadCfg() {
        try {
            File f = cfgFile();
            if (!f.exists()) return;
            byte[] b = new byte[128];
            FileInputStream in = new FileInputStream(f);
            int n = in.read(b);
            in.close();
            if (n <= 0) return;
            String[] p = new String(b, 0, n).trim().split("\\s+");
            try { if (p.length >= 1) mode = Integer.parseInt(p[0]); } catch (Exception e) {}
            try { if (p.length >= 2) fov = Integer.parseInt(p[1]); } catch (Exception e) {}
            try { if (p.length >= 3) gmin = Integer.parseInt(p[2]); } catch (Exception e) {}
            try { if (p.length >= 4) gmax = Integer.parseInt(p[3]); } catch (Exception e) {}
            try { if (p.length >= 5) scheme = Integer.parseInt(p[4]); } catch (Exception e) {}
            if (scheme != 0 && scheme != 1) scheme = 0;
            if (fov < 30 || fov > 179) fov = 101;
            if (gmin < 1 || gmin > 179) gmin = 30;
            if (gmax < 1 || gmax > 179) gmax = 80;
            if (gmin > gmax) { int t = gmin; gmin = gmax; gmax = t; }
        } catch (Exception e) {}
    }

    private void saveCfg() {
        boolean before = lastWriteOn;
        try {
            File f = cfgFile();
            FileOutputStream out = new FileOutputStream(f);
            out.write((mode + " " + fov + " " + gmin + " " + gmax + " " + scheme + "\n").getBytes());
            out.close();
        } catch (Exception e) {}
        boolean nowWrite = (mode & 1) != 0;
        lastWriteOn = nowWrite;
        // 点击“写入”从关到开的一瞬间，确保守护进程在跑（被杀过/没启动都会重新拉起）
        if (nowWrite && !before) {
            final Context app = getApplicationContext();
            new Thread(new Runnable() {
                public void run() {
                    try { MainActivity.startDaemon(app); } catch (Throwable t) { Dbg.log(app, "start daemon failed: " + t); }
                }
            }, "qsh-daemon").start();
        }
    }

    // 执行一次：临时把写入打开 + 触发范围放到 1..179（保证门控必过），1.8 秒后恢复原设置。
    // 走的是已经被验证有效的 cfg->qsh_fovd 自动写入路径，不依赖新版守护进程/触发文件。
    private void triggerOneShotWrite() {
        final int oldMode = mode, oldMin = gmin, oldMax = gmax;
        mode |= 1;
        gmin = 1;
        gmax = 179;
        saveCfg();
        updateUi();
        final int tmpMode = mode;
        Dbg.log(this, "one-shot cfg write fov=" + fov + " 1800ms oldMode=" + oldMode + " oldRange=" + oldMin + "-" + oldMax);
        Toast.makeText(this, "执行一次：写入 1.8 秒…", Toast.LENGTH_SHORT).show();
        uiHandler.postDelayed(new Runnable() {
            public void run() {
                if (gmin == 1 && gmax == 179) { gmin = oldMin; gmax = oldMax; }
                if (mode == tmpMode) mode = oldMode;
                saveCfg();
                updateUi();
                Dbg.log(OverlayService.this, "one-shot restored mode=" + mode + " range=" + gmin + "-" + gmax);
            }
        }, 1800);
    }

    private void exportLog() {
        try {
            File src = logFile();
            if (!src.exists()) return;
            String dir = "/storage/emulated/0/Download/DSH-Go";
            String dst = dir + "/qsh_fov_detect.csv";
            String cmd = "mkdir -p '" + dir + "'; cp '" + src.getAbsolutePath() + "' '" + dst + "'; chmod 666 '" + dst + "'";
            Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        } catch (Exception e) {}
    }

    private int overlayType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp((int) radiusDp));
        return g;
    }

    private Button mkButton(String text, int bg, int fg) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(fg);
        b.setTextSize(15);
        GradientDrawable bgd = round(bg, 14);
        b.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), bgd, null));
        b.setPadding(dp(10), dp(10), dp(10), dp(10));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setStateListAnimator(null);
        b.setOnTouchListener(new View.OnTouchListener() {
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.93f).scaleY(0.93f).setDuration(60).start();
                    v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                } else if (ev.getAction() == MotionEvent.ACTION_UP || ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(90).start();
                }
                return false;
            }
        });
        return b;
    }

    private EditText mkField(String text) {
        EditText e = new EditText(this);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(text);
        e.setTextColor(Theme.TEXT);
        e.setTextSize(15);
        e.setGravity(Gravity.CENTER);
        e.setSingleLine(true);
        e.setBackgroundDrawable(round(Theme.FIELD, 10));
        e.setPadding(dp(6), dp(6), dp(6), dp(6));
        return e;
    }

    private static final int[] kB1 = {0xFF1B2434, 0xFF151A24, 0xFF1D2838, 0xFF251A3D};
    private static final int[] kB2 = {0xFF0B1018, 0xFF0D1117, 0xFF0A0F18, 0xFF120C20};
    private static final int[] kBs = {0x4DFFFFFF, 0x26FFFFFF, 0x80FFD166, 0x66B79CFF};
    private static final int[] kFg = {0xFF9FB4D0, 0xFFB6C2D4, 0xFFFFE2A0, 0xFFD6C6FF};

    private float dpf(float v) { return v * getResources().getDisplayMetrics().density; }
    private float spf(float v) { return v * getResources().getDisplayMetrics().scaledDensity; }

    // 自绘悬浮球：4 款暗色样式，其中 2 号为“流彩”（轮廓+文字彩虹流动）
    private class BallView extends View {
        private final Paint pFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pRing = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int style = 0;
        private float ang = 0f;
        private int shW = -1, shH = -1, shStyle = -1;
        private LinearGradient fillGrad, textGrad;
        private SweepGradient ringGrad;
        private final android.graphics.Matrix ringMat = new android.graphics.Matrix();
        private final android.graphics.Matrix textMat = new android.graphics.Matrix();
        private final int[] RING = {0xFFFF5EC8, 0xFFFFE066, 0xFF5CFF9D, 0xFF3BE8FF, 0xFF7C5CFF, 0xFFFF5EC8};
        BallView(Context c) {
            super(c);
            pRing.setStyle(Paint.Style.STROKE);
            pText.setTypeface(Typeface.DEFAULT_BOLD);
            pText.setTextAlign(Paint.Align.CENTER);
        }
        void setStyle(int s) { style = s; shStyle = -1; invalidate(); }
        void setAngle(float a) { ang = a; if (style == 2) invalidate(); }
        private void ensureShaders(int w, int h, int i) {
            if (w == shW && h == shH && style == shStyle) return;
            shW = w; shH = h; shStyle = style;
            float cx = w / 2f;
            fillGrad = new LinearGradient(0, 0, w, h, kB1[i], kB2[i], Shader.TileMode.CLAMP);
            ringGrad = new SweepGradient(cx, h / 2f, RING, null);
            float P = dpf(64f);
            textGrad = new LinearGradient(cx - dpf(30f), 0, cx - dpf(30f) + P, 0, RING, null, Shader.TileMode.REPEAT);
        }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - dpf(2f);
            int i = Math.max(0, Math.min(3, style));
            ensureShaders((int) w, (int) h, i);
            pFill.setShader(fillGrad);
            c.drawCircle(cx, cy, r, pFill);
            pRing.setStrokeWidth(style == 2 ? dpf(3f) : dpf(1.6f));
            if (style == 2) {
                ringMat.setRotate(ang, cx, cy);
                ringGrad.setLocalMatrix(ringMat);
                pRing.setShader(ringGrad);
            } else {
                pRing.setShader(null);
                pRing.setColor(kBs[i]);
            }
            c.drawCircle(cx, cy, r - dpf(1f), pRing);
            String t = style == 1 ? "F" : "FOV";
            pText.setTextSize(spf(style == 1 ? 15f : 11f));
            if (style == 2) {
                // 一个完整彩虹周期(64dp) > 文本宽度：任意时刻三个字母颜色都不同；
                // REPEAT + 平移一个整周期，循环处首尾同色，连续流动不跳变。
                float P = dpf(64f);
                textMat.setTranslate(-(ang / 360f) * P, 0f);
                textGrad.setLocalMatrix(textMat);
                pText.setShader(textGrad);
            } else {
                pText.setShader(null);
                pText.setColor(kFg[i]);
            }
            Paint.FontMetrics fm = pText.getFontMetrics();
            c.drawText(t, cx, cy - (fm.ascent + fm.descent) / 2f, pText);
        }
    }

    private boolean ballFlowStopped = true;
    private float ballFlowAngle = 0f;

    // 低占用流彩：15fps 手写帧循环（原来 ValueAnimator 跟着屏幕刷新率跑，60~120fps 全在重画）
    private final Runnable ballFlowTick = new Runnable() {
        public void run() {
            if (ballFlowStopped || !(ball instanceof BallView) || ballStyle != 2) return;
            boolean on = true;
            try {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                on = pm == null || pm.isInteractive();
            } catch (Throwable ignored) {}
            long delay = on ? 33 : 1000;
            if (on) {
                ballFlowAngle += 4.57f;  // 360° / 2.6s × 33ms（30fps，渐变已缓存不产生分配）
                if (ballFlowAngle >= 360f) ballFlowAngle -= 360f;
                ((BallView) ball).setAngle(ballFlowAngle);
            }
            if (ball != null && !ballFlowStopped) ball.postDelayed(this, delay);
        }
    };

    private void updateBallFlow() {
        ballFlowStopped = true;
        if (ball != null) { try { ball.removeCallbacks(ballFlowTick); } catch (Throwable ignored) {} }
        boolean need = (ball instanceof BallView) && ballStyle == 2 && !panelAttached;
        if (!need) return;
        ballFlowStopped = false;
        ball.postDelayed(ballFlowTick, 33);
    }

    private void applyBallStyle() {
        if (!(ball instanceof BallView)) return;
        ((BallView) ball).setStyle(ballStyle);
        updateBallFlow();
    }

    // 开关防录制/防截屏：用 SKIP_SCREENSHOT 让悬浮窗在截屏/录屏里整个消失（不出现黑块）
    private int shieldRetry = 0;

    private void applySecure() {
        if (!secure) {
            shieldFallback = false;
            shieldRetry = 0;
            if (ball != null) CaptureShield.setExcluded(ball, false);
            if (panel != null) CaptureShield.setExcluded(panel, false);
            setSecureFlag(false);
            return;
        }
        // 隐藏 API 真不存在才退回 FLAG_SECURE；只是 View 还没 attach 就重试，不急着变黑块
        if (!CaptureShield.supported()) {
            shieldFallback = true;
            setSecureFlag(true);
            Dbg.log(this, "shield fallback FLAG_SECURE: " + CaptureShield.lastError
                    + " hidden=" + HiddenApiLite.lastError);
            Toast.makeText(this, "本机不支持无痕隐藏，改用黑块防录屏", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean has = false, ok = true;
        if (ball != null) { has = true; if (!CaptureShield.setExcluded(ball, true)) ok = false; }
        if (panel != null && panelAttached) { has = true; if (!CaptureShield.setExcluded(panel, true)) ok = false; }
        shieldFallback = false;
        setSecureFlag(false);
        if (ok) {
            shieldRetry = 0;
            Dbg.log(this, "shield skipScreenshot=" + (secure ? "on" : "off") + " ok=true has=" + has);
        } else if (shieldRetry < 6) {
            shieldRetry++;
            uiHandler.postDelayed(new Runnable() { public void run() { if (secure) applySecure(); } }, 150);
        } else {
            Dbg.log(this, "shield apply failed: " + CaptureShield.lastError);
        }
    }

    private void applySecureLater() {
        shieldRetry = 0;
        uiHandler.postDelayed(new Runnable() { public void run() { if (secure) applySecure(); } }, 250);
    }

    // 兜底：隐藏 API 不可用时退回 FLAG_SECURE（录屏里是黑块）
    private void setSecureFlag(boolean on) {
        int mask = WindowManager.LayoutParams.FLAG_SECURE;
        if (ballLp != null) {
            int old = ballLp.flags;
            ballLp.flags = on ? (ballLp.flags | mask) : (ballLp.flags & ~mask);
            if (old != ballLp.flags && ball != null) try { wm.updateViewLayout(ball, ballLp); } catch (Exception e) {}
        }
        if (panelLp != null) {
            int old = panelLp.flags;
            panelLp.flags = on ? (panelLp.flags | mask) : (panelLp.flags & ~mask);
            if (old != panelLp.flags && panel != null) try { wm.updateViewLayout(panel, panelLp); } catch (Exception e) {}
        }
    }

    private void stopBallPulse() {
        if (ballPulse != null) { try { ballPulse.cancel(); } catch (Exception e) {} ballPulse = null; }
    }

    private void startBallPulse() {
        // 流光/流彩只作用于面板；悬浮球不再呼吸缩放
    }

    private void ballPress(View v) {
        if (animStyle == 0) return;
        v.animate().cancel();
        float s = animStyle == 1 ? 0.88f : 0.92f;
        v.animate().scaleX(s).scaleY(s).setDuration(animStyle == 1 ? 110 : 70).start();
    }

    private void ballRelease(View v) {
        if (animStyle == 0) { v.setScaleX(1f); v.setScaleY(1f); return; }
        v.animate().cancel();
        v.animate().scaleX(1f).scaleY(1f)
                .setDuration(animStyle == 1 ? 320 : 120)
                .setInterpolator(animStyle == 1 ? new OvershootInterpolator(2.2f) : new DecelerateInterpolator())
                .start();
    }

    private void addBall() {
        BallView bv = new BallView(this);
        bv.setStyle(ballStyle);
        bv.setElevation(dpf(8f));
        ball = bv;
        updateBallFlow();
        int ballFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        ballLp = new WindowManager.LayoutParams(dp(54), dp(54), overlayType(),
                ballFlags, PixelFormat.TRANSLUCENT);
        ballLp.gravity = Gravity.TOP | Gravity.START;
        // 位置记忆：上次拖到哪，下次启动还在哪（越界自动夹回屏内）
        int mw0 = getResources().getDisplayMetrics().widthPixels - dp(54);
        int mh0 = getResources().getDisplayMetrics().heightPixels - dp(54);
        android.content.SharedPreferences bp = getSharedPreferences("qsh", MODE_PRIVATE);
        int bx = bp.getInt("ballX", dp(20));
        int by = bp.getInt("ballY", dp(200));
        if (bx < 0) bx = 0; else if (bx > mw0) bx = mw0;
        if (by < 0) by = 0; else if (by > mh0) by = mh0;
        ballLp.x = bx;
        ballLp.y = by;
        ball.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean moved;
            public boolean onTouch(View v, MotionEvent ev) {
                if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                    if (ballPulse != null) { try { ballPulse.cancel(); } catch (Exception e) {} ballPulse = null; }
                    downX = ev.getRawX(); downY = ev.getRawY();
                    startX = ballLp.x; startY = ballLp.y; moved = false;
                    ballPress(v);
                } else if (ev.getAction() == MotionEvent.ACTION_MOVE) {
                    int dx = (int)(ev.getRawX() - downX);
                    int dy = (int)(ev.getRawY() - downY);
                    if (Math.abs(dx) > dp(4) || Math.abs(dy) > dp(4)) moved = true;
                    ballLp.x = startX + dx; ballLp.y = startY + dy;
                    int mw = getResources().getDisplayMetrics().widthPixels - dp(54);
                    int mh = getResources().getDisplayMetrics().heightPixels - dp(54);
                    if (ballLp.x < 0) ballLp.x = 0;
                    if (ballLp.x > mw) ballLp.x = mw;
                    if (ballLp.y < 0) ballLp.y = 0;
                    if (ballLp.y > mh) ballLp.y = mh;
                    try { wm.updateViewLayout(v, ballLp); } catch (Exception e) {}
                    if (panel != null && panelLp != null) {
                        panelLp.x = panelX(); panelLp.y = panelY();
                        try { wm.updateViewLayout(panel, panelLp); } catch (Exception e) {}
                    }
                } else if (ev.getAction() == MotionEvent.ACTION_UP) {
                    ballRelease(v);
                    getSharedPreferences("qsh", MODE_PRIVATE).edit()
                            .putInt("ballX", ballLp.x).putInt("ballY", ballLp.y).apply();
                    if (!moved) {
                        v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP);
                        togglePanel();
                    }
                    startBallPulse();
                } else if (ev.getAction() == MotionEvent.ACTION_CANCEL) {
                    ballRelease(v);
                    getSharedPreferences("qsh", MODE_PRIVATE).edit()
                            .putInt("ballX", ballLp.x).putInt("ballY", ballLp.y).apply();
                    startBallPulse();
                }
                return true;
            }
        });
        try { wm.addView(ball, ballLp); Dbg.log(this, "ball added flags=" + ballFlags); }
        catch (Throwable t) {
            Dbg.log(this, "addView(ball) FAILED: " + android.util.Log.getStackTraceString(t));
            throw new RuntimeException(t);
        }
        if (secure) { applySecure(); applySecureLater(); }
        startBallPulse();
    }

    private int panelX() {
        int w = getResources().getDisplayMetrics().widthPixels;
        int pw = dp(316);
        int x = ballLp.x + dp(62);          // 优先在悬浮球右侧展开
        if (x + pw > w) x = ballLp.x - pw - dp(10);  // 右侧放不下就放左侧
        if (x < dp(8)) x = dp(8);
        if (x + pw > w) x = w - pw - dp(8);
        return x;
    }

    private int panelY() {
        int h = getResources().getDisplayMetrics().heightPixels;
        int y = ballLp.y;                    // 与球顶部对齐
        if (y + dp(430) > h) y = h - dp(430) - dp(8);
        if (y < dp(8)) y = dp(8);
        return y;
    }

    private void togglePanel() {
        if (panelAttached) { hidePanel(); return; }
        try { ensurePanelBuilt(); }
        catch (Throwable t) {
            Dbg.log(this, "ensurePanelBuilt failed: " + android.util.Log.getStackTraceString(t));
            Toast.makeText(this, "面板打不开：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        // 复用已预载/收起的面板：直接 addView，不再等 WebView 创建和解析
        int pw = panelLp != null ? panelLp.width : dp(320);
        if (web != null) { try { web.onResume(); } catch (Throwable ignored) {} }
        panelLp.x = panelX();
        panelLp.y = panelY();
        try { wm.addView(panel, panelLp); panelAttached = true; Dbg.log(this, "panel added w=" + pw + " x=" + panelLp.x + " y=" + panelLp.y); }
        catch (Throwable t) {
            android.util.Log.e("QSH", "add panel failed", t);
            Dbg.log(this, "addView(panel) FAILED: " + android.util.Log.getStackTraceString(t));
            panel = null;
            web = null;
            panelAttached = false;
            Toast.makeText(this, "面板打不开：" + t, Toast.LENGTH_LONG).show();
            return;
        }
        if (secure) applySecure();
        stopBallPulse();
        updateBallFlow();
        if (animStyle != 0) {
            panel.setAlpha(0f);
            panel.setTranslationX(dp(14));
            panel.animate().alpha(1f).translationX(0f)
                    .setDuration(animStyle == 1 ? 260 : 160)
                    .setInterpolator(animStyle == 1 ? new OvershootInterpolator(0.8f) : new DecelerateInterpolator())
                    .start();
        }
        if (secure) applySecureLater();
        startUiTick();
        updateUi();
    }

    // 创建面板视图但不挂到 WindowManager（可被 togglePanel 复用，也可在服务启动后预载）
    private void ensurePanelBuilt() {
        if (panel != null) return;
        Dbg.log(this, "ensurePanelBuilt style=" + Theme.STYLE);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        boolean built = false;
        if (Theme.STYLE == 4) {
            try { buildPanelWeb(); built = true; }
            catch (Throwable t) {
                android.util.Log.e("QSH", "web panel failed", t);
                try { if (web != null) { panel.removeView(web); web.destroy(); } } catch (Throwable ignore) {}
                web = null;
                panel.removeAllViews();
                Dbg.log(this, "web panel failed, fallback native: " + android.util.Log.getStackTraceString(t));
                Toast.makeText(this, "面板渲染失败，已切换兼容面板", Toast.LENGTH_LONG).show();
            }
        } else if (Theme.STYLE == 3) { buildPanelGlass(); built = true; }
        else if (Theme.STYLE == 1) { buildPanelB(); built = true; }
        else if (Theme.STYLE == 2) { buildPanelC(); built = true; }
        if (!built) buildPanelA();
        int pw = (Theme.STYLE == 1 && bPage == 0) ? WindowManager.LayoutParams.WRAP_CONTENT : (Theme.STYLE == 4 ? dp(320) : dp(316));
        int panelFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL;
        panelLp = new WindowManager.LayoutParams(pw,
                WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
                panelFlags, PixelFormat.TRANSLUCENT);
        panelLp.gravity = Gravity.TOP | Gravity.START;
        panelLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN;
    }

    // 服务起来后就把面板提前搭好（含 WebView 加载），这样第一次点球也是立刻弹出
    private void preloadPanel() {
        if (panel != null || panelAttached) return;
        try {
            ensurePanelBuilt();
            Dbg.log(this, "panel preloaded hidden");
            // 预载完成 1.8s 后如果还没打开，暂停 WebView（停掉页面动画/定时器），点开时再 onResume
            uiHandler.postDelayed(new Runnable() {
                public void run() {
                    if (!panelAttached && web != null) {
                        try { web.onPause(); } catch (Throwable ignored) {}
                    }
                }
            }, 1800);
        } catch (Throwable t) {
            Dbg.log(this, "preload failed: " + android.util.Log.getStackTraceString(t));
            try { if (panel != null) { wm.removeView(panel); } } catch (Throwable ignored) {}
            panel = null;
            web = null;
            panelLp = null;
        }
    }

    private void buildPanelA() {
        panel.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable bg = round(Theme.PANEL, Theme.RADIUS);
        bg.setStroke(dp(1), Theme.STROKE);
        panel.setBackgroundDrawable(bg);
        panel.setElevation(dp(14));

        // 标题 + 状态胶囊
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("广角");
        title.setTextColor(Theme.TEXT);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button mini = mkButton("缩小", Theme.FIELD, Theme.TEXT);
        mini.setTextSize(12);
        mini.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hidePanel(); }
        });
        LinearLayout.LayoutParams mip = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
        mip.rightMargin = dp(8);
        head.addView(mini, mip);
        statusPill = new TextView(this);
        statusPill.setTextSize(11);
        statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        head.addView(statusPill);
        panel.addView(head);

        // 大号数值 + FOV 标签
        LinearLayout valRow = new LinearLayout(this);
        valRow.setOrientation(LinearLayout.HORIZONTAL);
        valRow.setGravity(Gravity.CENTER);
        valRow.setPadding(0, dp(10), 0, dp(2));
        valueText = new TextView(this);
        valueText.setText(String.valueOf(fov));
        valueText.setTextColor(Theme.TEXT);
        valueText.setTextSize(40);
        valueText.setTypeface(Typeface.DEFAULT_BOLD);
        valRow.addView(valueText);
        TextView fovTag = new TextView(this);
        fovTag.setText("FOV");
        fovTag.setTextColor(Theme.SUB);
        fovTag.setTextSize(12);
        LinearLayout.LayoutParams ftp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        ftp.leftMargin = dp(6);
        valRow.addView(fovTag, ftp);
        panel.addView(valRow);

        // 滑块
        seek = new SeekBar(this);
        seek.setMax(149);
        seek.setProgress(fov - 30);
        seek.setProgressTintList(ColorStateList.valueOf(Theme.ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(Theme.ACCENT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(Theme.TRACK));
        panel.addView(seek, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 写入 FOV 开关
        sw = new Switch(this);
        sw.setText("写入 FOV");
        sw.setTextColor(Theme.TEXT);
        sw.setTextSize(15);
        sw.setChecked((mode & 1) != 0);
        sw.setThumbTintList(ColorStateList.valueOf(Theme.ACCENT));
        sw.setTrackTintList(ColorStateList.valueOf((Theme.ACCENT & 0x00FFFFFF) | 0x55000000));
        sw.setPadding(0, dp(2), 0, dp(2));
        sw.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            public void onCheckedChanged(CompoundButton b, boolean checked) {
                if (syncing) return;
                mode = checked ? (mode | 1) : (mode & ~1);
                saveCfg();
                updateUi();
            }
        });
        panel.addView(sw);

        // 防回收屏/防截屏开关（兼容面板）
        final Button secBtnA = mkButton("防录屏：" + (secure ? "开" : "关"), Theme.FIELD, Theme.TEXT);
        secBtnA.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                secure = !secure;
                getSharedPreferences("qsh", MODE_PRIVATE).edit().putBoolean("secure", secure).apply();
                applySecure();
                updateUi();
                ((Button) v).setText("防录屏：" + (secure ? "开" : "关"));
            }
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        slp.topMargin = dp(6);
        panel.addView(secBtnA, slp);

        // 手动执行一次写入（2 秒内连续强制写）
        Button onceBtnA = mkButton("执行一次写入", Theme.FIELD, Theme.TEXT);
        onceBtnA.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { triggerOneShotWrite(); }
        });
        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        olp.topMargin = dp(6);
        panel.addView(onceBtnA, olp);

        // 分隔线
        View div = new View(this);
        div.setBackgroundColor(Theme.DIVIDER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1));
        dlp.topMargin = dp(8); dlp.bottomMargin = dp(10);
        panel.addView(div, dlp);

        // 触发范围（用 − / + 步进按钮，不弹键盘；面板不抢焦点，游戏不会暂停渲染）
        TextView sec = new TextView(this);
        sec.setText("写入触发范围（当前 FOV 在区间内才写）");
        sec.setTextColor(Theme.SUB);
        sec.setTextSize(12);
        panel.addView(sec);

        final TextView gminVal = new TextView(this);
        final TextView gmaxVal = new TextView(this);
        gminVal.setText(String.valueOf(gmin));
        gmaxVal.setText(String.valueOf(gmax));
        gminVal.setTextColor(Theme.TEXT); gminVal.setTextSize(15); gminVal.setGravity(Gravity.CENTER);
        gmaxVal.setTextColor(Theme.TEXT); gmaxVal.setTextSize(15); gmaxVal.setGravity(Gravity.CENTER);

        LinearLayout minRow = new LinearLayout(this);
        minRow.setOrientation(LinearLayout.HORIZONTAL);
        minRow.setGravity(Gravity.CENTER_VERTICAL);
        minRow.setPadding(0, dp(6), 0, 0);
        TextView lmin = new TextView(this);
        lmin.setText("下限");
        lmin.setTextColor(Theme.TEXT);
        lmin.setTextSize(14);
        minRow.addView(lmin, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button minDec = mkButton("−", Theme.FIELD, Theme.TEXT);
        minDec.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (gmin > 1) { gmin--; gminVal.setText(String.valueOf(gmin)); saveCfg(); }
            }
        });
        minRow.addView(minDec, new LinearLayout.LayoutParams(dp(42), dp(38)));
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT);
        minRow.addView(gminVal, vp);
        Button minInc = mkButton("+", Theme.FIELD, Theme.TEXT);
        minInc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (gmin < 179) { gmin++; gminVal.setText(String.valueOf(gmin)); saveCfg(); }
            }
        });
        minRow.addView(minInc, new LinearLayout.LayoutParams(dp(42), dp(38)));
        panel.addView(minRow);

        LinearLayout maxRow = new LinearLayout(this);
        maxRow.setOrientation(LinearLayout.HORIZONTAL);
        maxRow.setGravity(Gravity.CENTER_VERTICAL);
        maxRow.setPadding(0, dp(6), 0, 0);
        TextView lmax = new TextView(this);
        lmax.setText("上限");
        lmax.setTextColor(Theme.TEXT);
        lmax.setTextSize(14);
        maxRow.addView(lmax, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button maxDec = mkButton("−", Theme.FIELD, Theme.TEXT);
        maxDec.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (gmax > 1) { gmax--; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); }
            }
        });
        maxRow.addView(maxDec, new LinearLayout.LayoutParams(dp(42), dp(38)));
        maxRow.addView(gmaxVal, new LinearLayout.LayoutParams(dp(48), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button maxInc = mkButton("+", Theme.FIELD, Theme.TEXT);
        maxInc.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (gmax < 179) { gmax++; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); }
            }
        });
        maxRow.addView(maxInc, new LinearLayout.LayoutParams(dp(42), dp(38)));
        panel.addView(maxRow);

        // 检测日志按钮行
        LinearLayout detRow = new LinearLayout(this);
        detRow.setOrientation(LinearLayout.HORIZONTAL);
        detRow.setPadding(0, dp(6), 0, 0);
        detectBtn = mkButton("开始检测", Theme.FIELD, Theme.TEXT);
        detectBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) != 0) {
                    mode &= ~2;
                    exportLog();
                } else {
                    try { new FileOutputStream(logFile(), false).close(); } catch (Exception e) {}
                    mode |= 2;
                }
                saveCfg();
                updateUi();
                Toast.makeText(OverlayService.this, (mode & 2) != 0 ? "已开始检测" : "已停止检测，日志已导出", Toast.LENGTH_SHORT).show();
            }
        });
        detRow.addView(detectBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button markBtn = mkButton("打标记", Theme.FIELD, Theme.TEXT);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        mp.leftMargin = dp(8);
        markBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) == 0) {
                    Toast.makeText(OverlayService.this, "请先开始检测", Toast.LENGTH_SHORT).show();
                    return;
                }
                try {
                    FileOutputStream out = new FileOutputStream(logFile(), true);
                    out.write(("MARK," + System.currentTimeMillis() + "\n").getBytes());
                    out.close();
                    Toast.makeText(OverlayService.this, "已标记", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {}
            }
        });
        detRow.addView(markBtn, mp);
        Button exportBtn = mkButton("导出", Theme.FIELD, Theme.TEXT);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, dp(46), 0.7f);
        xp.leftMargin = dp(8);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                exportLog();
                Toast.makeText(OverlayService.this, "日志已导出到 Download/DSH-Go", Toast.LENGTH_SHORT).show();
            }
        });
        detRow.addView(exportBtn, xp);
        panel.addView(detRow);

        // 销毁悬浮球（广角继续运行）
        Button closeBtn = mkButton("关闭悬浮球 · 广角继续运行", Theme.CLOSE_BG, Theme.CLOSE_FG);
        closeBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopSelf();
            }
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        clp.topMargin = dp(8);
        panel.addView(closeBtn, clp);

        // 彻底退出：停止写入、杀守护进程、关闭悬浮窗
        Button exitBtn = mkButton("退出程序 · 停止写入并退出", Theme.CLOSE_BG, Theme.CLOSE_FG);
        exitBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exitAppNow(); }
        });
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46));
        elp.topMargin = dp(6);
        panel.addView(exitBtn, elp);

        // 滑块：拖动即生效
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser || syncing) return;
                fov = 30 + progress;
                syncing = true;
                valueText.setText(String.valueOf(fov));
                syncing = false;
                saveCfg();
                updateUi();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });

        updateUi();
    }

    // ---------- B 版：横向悬浮条（主界面）+ 设置页 ----------
    private void buildPanelB() {
        valueText = null; writeBtn = null; sw = null; detectBtn = null; seek = null; statusPill = null; dial = null;
        if (bPage == 0) {
            panel.setOrientation(LinearLayout.HORIZONTAL);
            panel.setGravity(Gravity.CENTER_VERTICAL);
            panel.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable bg = round(Theme.PANEL, Theme.RADIUS);
            bg.setStroke(dp(1), Theme.STROKE);
            panel.setBackgroundDrawable(bg);
            panel.setElevation(dp(14));

            Button minus = mkButton("−", Theme.FIELD, Theme.TEXT);
            minus.setTextSize(20);
            minus.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (fov > 30) fov--;
                    valueText.setText(String.valueOf(fov));
                    saveCfg(); updateUi();
                }
            });
            panel.addView(minus, new LinearLayout.LayoutParams(dp(40), dp(40)));

            valueText = new TextView(this);
            valueText.setText(String.valueOf(fov));
            valueText.setTextColor(Theme.TEXT);
            valueText.setTextSize(26);
            valueText.setTypeface(Typeface.DEFAULT_BOLD);
            valueText.setGravity(Gravity.CENTER);
            panel.addView(valueText, new LinearLayout.LayoutParams(dp(62), LinearLayout.LayoutParams.WRAP_CONTENT));

            Button plus = mkButton("+", Theme.FIELD, Theme.TEXT);
            plus.setTextSize(20);
            plus.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if (fov < 179) fov++;
                    valueText.setText(String.valueOf(fov));
                    saveCfg(); updateUi();
                }
            });
            panel.addView(plus, new LinearLayout.LayoutParams(dp(40), dp(40)));

            writeBtn = mkButton("", Theme.FIELD, Theme.TEXT);
            writeBtn.setTextSize(15);
            writeBtn.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { mode ^= 1; saveCfg(); updateUi(); }
            });
            LinearLayout.LayoutParams wp = new LinearLayout.LayoutParams(dp(52), dp(40));
            wp.leftMargin = dp(8);
            panel.addView(writeBtn, wp);

            Button more = mkButton("···", Theme.FIELD, Theme.TEXT);
            more.setTextSize(16);
            more.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { bPage = 1; removePanel(); togglePanel(); }
            });
            LinearLayout.LayoutParams mp2 = new LinearLayout.LayoutParams(dp(44), dp(40));
            mp2.leftMargin = dp(6);
            panel.addView(more, mp2);
            updateUi();
            return;
        }
        // ---- 设置页 ----
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(18), dp(14), dp(18), dp(14));
        GradientDrawable bg = round(Theme.PANEL, Theme.RADIUS);
        bg.setStroke(dp(1), Theme.STROKE);
        panel.setBackgroundDrawable(bg);
        panel.setElevation(dp(14));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Button back = mkButton("‹ 返回", Theme.FIELD, Theme.TEXT);
        back.setTextSize(13);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { bPage = 0; removePanel(); togglePanel(); }
        });
        head.addView(back, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)));
        TextView title = new TextView(this);
        title.setText("  设置");
        title.setTextColor(Theme.TEXT);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button mini = mkButton("缩小", Theme.FIELD, Theme.TEXT);
        mini.setTextSize(12);
        mini.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hidePanel(); }
        });
        head.addView(mini, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)));
        panel.addView(head);

        seek = new SeekBar(this);
        seek.setMax(149);
        seek.setProgress(fov - 30);
        seek.setProgressTintList(ColorStateList.valueOf(Theme.ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(Theme.ACCENT));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(Theme.TRACK));
        panel.addView(seek, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout rr = new LinearLayout(this);
        rr.setOrientation(LinearLayout.HORIZONTAL);
        rr.setGravity(Gravity.CENTER_VERTICAL);
        rr.setPadding(0, dp(4), 0, 0);
        TextView rl = new TextView(this);
        rl.setText("触发范围");
        rl.setTextColor(Theme.SUB);
        rl.setTextSize(12);
        rr.addView(rl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView gminVal = new TextView(this);
        final TextView gmaxVal = new TextView(this);
        gminVal.setText(String.valueOf(gmin)); gmaxVal.setText(String.valueOf(gmax));
        gminVal.setTextColor(Theme.TEXT); gmaxVal.setTextColor(Theme.TEXT);
        gminVal.setTextSize(14); gmaxVal.setTextSize(14);
        gminVal.setGravity(Gravity.CENTER); gmaxVal.setGravity(Gravity.CENTER);
        Button md = mkButton("−", Theme.FIELD, Theme.TEXT);
        md.setTextSize(14);
        md.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin > 1) { gmin--; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        rr.addView(md, new LinearLayout.LayoutParams(dp(34), dp(34)));
        rr.addView(gminVal, new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button mi = mkButton("+", Theme.FIELD, Theme.TEXT);
        mi.setTextSize(14);
        mi.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin < 179) { gmin++; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        rr.addView(mi, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView tilde = new TextView(this);
        tilde.setText(" ~ ");
        tilde.setTextColor(Theme.SUB);
        rr.addView(tilde);
        Button xd = mkButton("−", Theme.FIELD, Theme.TEXT);
        xd.setTextSize(14);
        xd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax > 1) { gmax--; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        rr.addView(xd, new LinearLayout.LayoutParams(dp(34), dp(34)));
        rr.addView(gmaxVal, new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button xi = mkButton("+", Theme.FIELD, Theme.TEXT);
        xi.setTextSize(14);
        xi.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax < 179) { gmax++; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        rr.addView(xi, new LinearLayout.LayoutParams(dp(34), dp(34)));
        panel.addView(rr);

        LinearLayout detRow = new LinearLayout(this);
        detRow.setOrientation(LinearLayout.HORIZONTAL);
        detRow.setPadding(0, dp(8), 0, 0);
        detectBtn = mkButton("开始检测", Theme.FIELD, Theme.TEXT);
        detectBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) != 0) { mode &= ~2; exportLog(); }
                else { try { new FileOutputStream(logFile(), false).close(); } catch (Exception e) {} mode |= 2; }
                saveCfg(); updateUi();
                Toast.makeText(OverlayService.this, (mode & 2) != 0 ? "已开始检测" : "已停止检测，日志已导出", Toast.LENGTH_SHORT).show();
            }
        });
        detRow.addView(detectBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        Button markBtn = mkButton("打标记", Theme.FIELD, Theme.TEXT);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        mp.leftMargin = dp(8);
        markBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) == 0) { Toast.makeText(OverlayService.this, "请先开始检测", Toast.LENGTH_SHORT).show(); return; }
                try {
                    FileOutputStream out = new FileOutputStream(logFile(), true);
                    out.write(("MARK," + System.currentTimeMillis() + "\n").getBytes());
                    out.close();
                    Toast.makeText(OverlayService.this, "已标记", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {}
            }
        });
        detRow.addView(markBtn, mp);
        Button exportBtn = mkButton("导出", Theme.FIELD, Theme.TEXT);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, dp(46), 0.7f);
        xp.leftMargin = dp(8);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportLog(); Toast.makeText(OverlayService.this, "日志已导出到 Download/DSH-Go", Toast.LENGTH_SHORT).show(); }
        });
        detRow.addView(exportBtn, xp);
        panel.addView(detRow);

        Button closeBtn = mkButton("关闭悬浮球 · 广角继续运行", 0x00000000, Theme.SUB);
        closeBtn.setTextSize(13);
        closeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { stopSelf(); } });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        panel.addView(closeBtn, clp);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser || syncing) return;
                fov = 30 + progress;
                saveCfg(); updateUi();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        updateUi();
    }

    // ---------- C 版：圆形转盘（主界面）+ 设置页 ----------
    private void buildPanelC() {
        valueText = null; writeBtn = null; sw = null; detectBtn = null; seek = null; statusPill = null; dial = null;
        segWrite = null; segDetect = null;
        if (cPage == 0) {
            panel.setPadding(dp(18), dp(14), dp(18), dp(14));
            GradientDrawable bg = round(Theme.PANEL, Theme.RADIUS);
            bg.setStroke(dp(2), Theme.STROKE);
            panel.setBackgroundDrawable(bg);
            panel.setElevation(dp(14));

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = new TextView(this);
            title.setText("广角");
            title.setTextColor(Theme.ACCENT);
            title.setTextSize(17);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            statusPill = new TextView(this);
            statusPill.setTextSize(11);
            statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
            head.addView(statusPill);
            Button mini = mkButton("缩小", Theme.FIELD, Theme.TEXT);
            mini.setTextSize(12);
            mini.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hidePanel(); } });
            LinearLayout.LayoutParams mip = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34));
            mip.leftMargin = dp(8);
            head.addView(mini, mip);
            panel.addView(head);

            dial = new DialView(this);
            dial.setValue(fov);
            dial.setListener(new DialView.Listener() {
                public void onValue(int v) {
                    fov = v;
                    saveCfg(); updateUi();
                }
            });
            panel.addView(dial, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout seg = new LinearLayout(this);
            seg.setOrientation(LinearLayout.HORIZONTAL);
            seg.setPadding(0, dp(6), 0, 0);
            segWrite = mkButton("写入 · 关", Theme.FIELD, Theme.SUB);
            segWrite.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { mode ^= 1; saveCfg(); updateUi(); } });
            seg.addView(segWrite, new LinearLayout.LayoutParams(0, dp(44), 1f));
            segDetect = mkButton("检测 · 关", Theme.FIELD, Theme.SUB);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            sp.leftMargin = dp(8);
            segDetect.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    if ((mode & 2) != 0) { mode &= ~2; exportLog(); }
                    else { try { new FileOutputStream(logFile(), false).close(); } catch (Exception e) {} mode |= 2; }
                    saveCfg(); updateUi();
                    Toast.makeText(OverlayService.this, (mode & 2) != 0 ? "已开始检测" : "已停止检测，日志已导出", Toast.LENGTH_SHORT).show();
                }
            });
            seg.addView(segDetect, sp);
            panel.addView(seg);

            Button more = mkButton("设置 ›", Theme.FIELD, Theme.TEXT);
            more.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { cPage = 1; removePanel(); togglePanel(); }
            });
            LinearLayout.LayoutParams mp2 = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
            mp2.topMargin = dp(8);
            panel.addView(more, mp2);
            updateUi();
            return;
        }
        // ---- 设置页 ----
        panel.setPadding(dp(18), dp(14), dp(18), dp(14));
        GradientDrawable bg = round(Theme.PANEL, Theme.RADIUS);
        bg.setStroke(dp(2), Theme.STROKE);
        panel.setBackgroundDrawable(bg);
        panel.setElevation(dp(14));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        Button back = mkButton("‹ 转盘", Theme.FIELD, Theme.TEXT);
        back.setTextSize(13);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cPage = 0; removePanel(); togglePanel(); }
        });
        head.addView(back, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36)));
        TextView title = new TextView(this);
        title.setText("  设置");
        title.setTextColor(Theme.ACCENT);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button mini = mkButton("缩小", Theme.FIELD, Theme.TEXT);
        mini.setTextSize(12);
        mini.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { hidePanel(); } });
        head.addView(mini, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)));
        panel.addView(head);

        final TextView gminVal = new TextView(this);
        final TextView gmaxVal = new TextView(this);
        gminVal.setText(String.valueOf(gmin)); gmaxVal.setText(String.valueOf(gmax));
        gminVal.setTextColor(Theme.TEXT); gmaxVal.setTextColor(Theme.TEXT);
        gminVal.setTextSize(15); gmaxVal.setTextSize(15);
        gminVal.setGravity(Gravity.CENTER); gmaxVal.setGravity(Gravity.CENTER);
        TextView sec = new TextView(this);
        sec.setText("触发范围");
        sec.setTextColor(Theme.SUB);
        sec.setTextSize(12);
        sec.setPadding(0, dp(8), 0, 0);
        panel.addView(sec);
        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setGravity(Gravity.CENTER_VERTICAL);
        r1.setPadding(0, dp(4), 0, 0);
        TextView l1 = new TextView(this); l1.setText("下限"); l1.setTextColor(Theme.TEXT); l1.setTextSize(14);
        r1.addView(l1, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button d1 = mkButton("−", Theme.FIELD, Theme.TEXT);
        d1.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin > 1) { gmin--; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        r1.addView(d1, new LinearLayout.LayoutParams(dp(42), dp(36)));
        r1.addView(gminVal, new LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button i1 = mkButton("+", Theme.FIELD, Theme.TEXT);
        i1.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin < 179) { gmin++; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        r1.addView(i1, new LinearLayout.LayoutParams(dp(42), dp(36)));
        panel.addView(r1);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setGravity(Gravity.CENTER_VERTICAL);
        r2.setPadding(0, dp(4), 0, 0);
        TextView l2 = new TextView(this); l2.setText("上限"); l2.setTextColor(Theme.TEXT); l2.setTextSize(14);
        r2.addView(l2, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button d2 = mkButton("−", Theme.FIELD, Theme.TEXT);
        d2.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax > 1) { gmax--; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        r2.addView(d2, new LinearLayout.LayoutParams(dp(42), dp(36)));
        r2.addView(gmaxVal, new LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button i2 = mkButton("+", Theme.FIELD, Theme.TEXT);
        i2.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax < 179) { gmax++; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        r2.addView(i2, new LinearLayout.LayoutParams(dp(42), dp(36)));
        panel.addView(r2);

        LinearLayout bot = new LinearLayout(this);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setPadding(0, dp(10), 0, 0);
        Button markBtn = mkButton("打标记", Theme.FIELD, Theme.TEXT);
        markBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) == 0) { Toast.makeText(OverlayService.this, "请先开启检测", Toast.LENGTH_SHORT).show(); return; }
                try {
                    FileOutputStream out = new FileOutputStream(logFile(), true);
                    out.write(("MARK," + System.currentTimeMillis() + "\n").getBytes());
                    out.close();
                    Toast.makeText(OverlayService.this, "已标记", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {}
            }
        });
        bot.addView(markBtn, new LinearLayout.LayoutParams(0, dp(44), 1f));
        Button exportBtn = mkButton("导出日志", Theme.FIELD, Theme.TEXT);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        xp.leftMargin = dp(8);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportLog(); Toast.makeText(OverlayService.this, "日志已导出到 Download/DSH-Go", Toast.LENGTH_SHORT).show(); }
        });
        bot.addView(exportBtn, xp);
        panel.addView(bot);

        Button closeBtn = mkButton("关闭悬浮球 · 广角继续运行", 0xFF2A1B3A, Theme.CLOSE_FG);
        closeBtn.setTextSize(13);
        closeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { stopSelf(); } });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
        clp.topMargin = dp(8);
        panel.addView(closeBtn, clp);
        updateUi();
    }

    // ---------- 现代玻璃版（iOS 26 Liquid Glass 风格） ----------
    private void buildPanelGlass() {
        valueText = null; writeBtn = null; sw = null; detectBtn = null; seek = null; statusPill = null; dial = null;
        segWrite = null; segDetect = null;
        panel.setPadding(dp(22), dp(18), dp(22), dp(18));
        GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xE61C2738, 0xF20A0F1A});
        bg.setCornerRadius(dp(32));
        bg.setStroke(dp(1), 0x4DFFFFFF);
        panel.setBackgroundDrawable(bg);
        panel.setElevation(dp(18));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("FOV");
        title.setTextColor(Theme.SUB);
        title.setTextSize(13);
        title.setLetterSpacing(0.25f);
        head.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button mini = mkButton("缩小", 0x1FFFFFFF, Theme.TEXT);
        mini.setTextSize(12);
        mini.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { hidePanel(); }
        });
        head.addView(mini, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34)));
        panel.addView(head);

        LinearLayout valRow = new LinearLayout(this);
        valRow.setOrientation(LinearLayout.HORIZONTAL);
        valRow.setGravity(Gravity.CENTER);
        valRow.setPadding(0, dp(8), 0, 0);
        valueText = new TextView(this);
        valueText.setText(String.valueOf(fov));
        valueText.setTextColor(0xFFFFFFFF);
        valueText.setTextSize(68);
        valueText.setTypeface(Typeface.DEFAULT_BOLD);
        valRow.addView(valueText);
        statusPill = new TextView(this);
        statusPill.setTextSize(11);
        statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
        LinearLayout.LayoutParams spp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spp.leftMargin = dp(10);
        valRow.addView(statusPill, spp);
        panel.addView(valRow);

        seek = new SeekBar(this);
        seek.setMax(149);
        seek.setProgress(fov - 30);
        seek.setProgressTintList(ColorStateList.valueOf(Theme.ACCENT));
        seek.setThumbTintList(ColorStateList.valueOf(0xFFFFFFFF));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        panel.addView(seek, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 胶囊分段：写入 / 检测
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackgroundDrawable(round(0x1FFFFFFF, 24));
        seg.setPadding(dp(4), dp(4), dp(4), dp(4));
        segWrite = mkButton("写入", 0x00000000, Theme.TEXT);
        segWrite.setTextSize(15);
        segWrite.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { mode ^= 1; saveCfg(); updateUi(); }
        });
        seg.addView(segWrite, new LinearLayout.LayoutParams(0, dp(40), 1f));
        segDetect = mkButton("检测", 0x00000000, Theme.TEXT);
        segDetect.setTextSize(15);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        sp.leftMargin = dp(4);
        segDetect.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) != 0) { mode &= ~2; exportLog(); }
                else { try { new FileOutputStream(logFile(), false).close(); } catch (Exception e) {} mode |= 2; }
                saveCfg(); updateUi();
                Toast.makeText(OverlayService.this, (mode & 2) != 0 ? "已开始检测" : "已停止检测，日志已导出", Toast.LENGTH_SHORT).show();
            }
        });
        seg.addView(segDetect, sp);
        panel.addView(seg);

        // 触发范围
        LinearLayout rr = new LinearLayout(this);
        rr.setOrientation(LinearLayout.HORIZONTAL);
        rr.setGravity(Gravity.CENTER_VERTICAL);
        rr.setPadding(0, dp(12), 0, 0);
        TextView rl = new TextView(this);
        rl.setText("范围");
        rl.setTextColor(Theme.SUB);
        rl.setTextSize(12);
        rr.addView(rl, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final TextView gminVal = new TextView(this);
        final TextView gmaxVal = new TextView(this);
        gminVal.setText(String.valueOf(gmin)); gmaxVal.setText(String.valueOf(gmax));
        gminVal.setTextColor(Theme.TEXT); gmaxVal.setTextColor(Theme.TEXT);
        gminVal.setTextSize(14); gmaxVal.setTextSize(14);
        gminVal.setGravity(Gravity.CENTER); gmaxVal.setGravity(Gravity.CENTER);
        Button md = mkButton("−", 0x1FFFFFFF, Theme.TEXT);
        md.setTextSize(14);
        md.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin > 1) { gmin--; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        rr.addView(md, new LinearLayout.LayoutParams(dp(34), dp(34)));
        rr.addView(gminVal, new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button mi = mkButton("+", 0x1FFFFFFF, Theme.TEXT);
        mi.setTextSize(14);
        mi.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmin < 179) { gmin++; gminVal.setText(String.valueOf(gmin)); saveCfg(); } } });
        rr.addView(mi, new LinearLayout.LayoutParams(dp(34), dp(34)));
        TextView tilde = new TextView(this);
        tilde.setText(" ~ ");
        tilde.setTextColor(Theme.SUB);
        rr.addView(tilde);
        Button xd = mkButton("−", 0x1FFFFFFF, Theme.TEXT);
        xd.setTextSize(14);
        xd.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax > 1) { gmax--; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        rr.addView(xd, new LinearLayout.LayoutParams(dp(34), dp(34)));
        rr.addView(gmaxVal, new LinearLayout.LayoutParams(dp(34), LinearLayout.LayoutParams.WRAP_CONTENT));
        Button xi = mkButton("+", 0x1FFFFFFF, Theme.TEXT);
        xi.setTextSize(14);
        xi.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { if (gmax < 179) { gmax++; gmaxVal.setText(String.valueOf(gmax)); saveCfg(); } } });
        rr.addView(xi, new LinearLayout.LayoutParams(dp(34), dp(34)));
        panel.addView(rr);

        LinearLayout bot = new LinearLayout(this);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setPadding(0, dp(10), 0, 0);
        Button markBtn = mkButton("打标记", 0x1FFFFFFF, Theme.TEXT);
        markBtn.setTextSize(14);
        markBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if ((mode & 2) == 0) { Toast.makeText(OverlayService.this, "请先开启检测", Toast.LENGTH_SHORT).show(); return; }
                try {
                    FileOutputStream out = new FileOutputStream(logFile(), true);
                    out.write(("MARK," + System.currentTimeMillis() + "\n").getBytes());
                    out.close();
                    Toast.makeText(OverlayService.this, "已标记", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {}
            }
        });
        bot.addView(markBtn, new LinearLayout.LayoutParams(0, dp(42), 1f));
        Button exportBtn = mkButton("导出日志", 0x1FFFFFFF, Theme.TEXT);
        exportBtn.setTextSize(14);
        LinearLayout.LayoutParams xp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        xp.leftMargin = dp(8);
        exportBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { exportLog(); Toast.makeText(OverlayService.this, "日志已导出到 Download/DSH-Go", Toast.LENGTH_SHORT).show(); }
        });
        bot.addView(exportBtn, xp);
        panel.addView(bot);

        Button closeBtn = mkButton("关闭悬浮球 · 广角继续运行", 0x00000000, Theme.SUB);
        closeBtn.setTextSize(12);
        closeBtn.setOnClickListener(new View.OnClickListener() { public void onClick(View v) { stopSelf(); } });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(38));
        clp.topMargin = dp(2);
        panel.addView(closeBtn, clp);

        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser || syncing) return;
                fov = 30 + progress;
                valueText.setText(String.valueOf(fov));
                saveCfg(); updateUi();
            }
            public void onStartTrackingTouch(SeekBar s) {}
            public void onStopTrackingTouch(SeekBar s) {}
        });
        updateUi();
    }

    private String readAsset(String name) {
        try {
            java.io.InputStream in = getAssets().open(name);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[4096]; int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Exception e) { return ""; }
    }

    // ---------- Web 版：WebView + daisyUI（现成组件库） ----------
    private void buildPanelWeb() {
        webReady = false;
        valueText = null; writeBtn = null; sw = null; detectBtn = null; seek = null; statusPill = null; dial = null;
        segWrite = null; segDetect = null;
        panel.setPadding(0, 0, 0, 0);
        panel.setBackgroundColor(0x00000000);
        web = new WebView(this);
        web.setBackgroundColor(0);
        WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        ws.setUseWideViewPort(true);
        ws.setLoadWithOverviewMode(true);
        try { ws.setBlockNetworkLoads(true); } catch (Throwable ignored) {}
        try { ws.setAllowFileAccess(false); } catch (Throwable ignored) {}
        try { ws.setAllowContentAccess(false); } catch (Throwable ignored) {}
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        web.addJavascriptInterface(new JsApi(), "Qsh");
        // 把 CSS/JS 全部内联进单个 HTML：页面不再请求任何外部资源，
        // 即使系统 WebView 的联网/资源加载被 VPN 或网络策略卡住也能渲染。
        if (panelHtmlCache == null) {
            String html = readAsset("panel.html");
            html = html.replace("<link rel=\"stylesheet\" href=\"daisyui.css\">",
                    "<style>" + readAsset("daisyui.css") + "</style>");
            html = html.replace("<link rel=\"stylesheet\" href=\"common.css\">",
                    "<style>" + readAsset("common.css") + "</style>");
            html = html.replace("<script src=\"common.js\"></script>",
                    "<script>" + readAsset("common.js") + "</script>");
            panelHtmlCache = html;
        }
        web.setWebViewClient(new android.webkit.WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                Dbg.log(OverlayService.this, "web onPageFinished");
            }
            @Override public void onReceivedError(WebView view, android.webkit.WebResourceRequest req,
                                                  android.webkit.WebResourceError err) {
                Dbg.log(OverlayService.this, "web error " + err.getErrorCode() + " " + err.getDescription());
            }
        });
        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override public boolean onConsoleMessage(android.webkit.ConsoleMessage cm) {
                Dbg.log(OverlayService.this, "web console: " + cm.message());
                return true;
            }
        });
        // 用固定 https 源做 baseURL：页面资源已全部内联且禁网，不影响离线渲染；
        // 同时 localStorage 可用，面板主题/外观设置能像以前一样持久化。
        web.loadDataWithBaseURL("https://qsh.local/", panelHtmlCache, "text/html", "utf-8", null);
        panel.addView(web, new LinearLayout.LayoutParams(dp(320), dp(420)));
        web.postDelayed(new Runnable() { public void run() { fitWeb(); } }, 300);
        web.postDelayed(new Runnable() { public void run() {
            if (web != null && !webReady) {
                Dbg.log(OverlayService.this, "web not ready after 900ms -> native fallback");
                fallbackToNativePanel("web timeout");
            }
        } }, 900);
        updateUi();
    }

    private void fallbackToNativePanel(String why) {
        if (panel == null) return;
        Dbg.log(this, "fallback native panel: " + why);
        try { if (web != null) { panel.removeView(web); web.destroy(); } } catch (Throwable ignored) {}
        web = null;
        webReady = false;
        panel.removeAllViews();
        panel.setBackgroundColor(0x00000000);
        buildPanelA();
        updateUi();
    }

    private void fitWeb() {
        if (web == null) return;
        web.evaluateJavascript("Math.ceil(document.body.getBoundingClientRect().height)", new android.webkit.ValueCallback<String>() {
            public void onReceiveValue(String v) {
                try {
                    if (v == null || v.equals("null")) return;
                    int cssPx = Integer.parseInt(v.trim());
                    // WebView 里 CSS px 已经等于 dp（viewport width=device-width, initial-scale=1），
                    // 不能再除 density，否则高度被压成 1/density 导致显示不全。
                    int hdp = cssPx + 6;
                    if (hdp < 200) hdp = 200;
                    if (hdp > 640) hdp = 640;
                    ViewGroup.LayoutParams lp = web.getLayoutParams();
                    if (lp != null) { lp.height = dp(hdp); web.setLayoutParams(lp); }
                } catch (Exception e) {}
            }
        });
    }

    private String detectLogState() {
        try {
            File f = logFile();
            if (!f.exists() || f.length() == 0) return "empty";
            int n = (int) Math.min(65536L, f.length());
            byte[] buf = new byte[n];
            FileInputStream in = new FileInputStream(f);
            int r = in.read(buf);
            in.close();
            if (r <= 0) return "empty";
            String s = new String(buf, 0, r);
            if (s.contains("CAM ")) return "cam";
            if (s.contains("player=0x")) return "player";
            if (s.contains("player=0 (")) return "nomatch";
            if (s.contains("未找到游戏进程")) return "nogame";
            if (s.contains("libUE4")) return "nobase";
            return "data";
        } catch (Throwable t) {
            return "empty";
        }
    }

    private void toastDetectStatus() {
        if ((mode & 2) == 0) return;
        String st = detectLogState();
        String msg;
        if (st.equals("cam")) msg = "检测运行中：已找到相机 FOV 候选";
        else if (st.equals("player")) msg = "检测运行中：已找到本地角色，正在分析候选";
        else if (st.equals("nomatch")) msg = "检测程序已运行，但还未找到本地角色（请进入训练场/对局）";
        else if (st.equals("nogame")) msg = "检测程序已运行，但未找到游戏进程（请先进入训练场/对局）";
        else if (st.equals("nobase")) msg = "检测程序已运行，但未找到 libUE4.so（版本或权限问题）";
        else if (st.equals("data")) msg = "检测程序已运行，日志已开始记录";
        else msg = "未收到检测日志：守护进程可能未启动，请确认 root 授权";
        detectStatus = st;
        updateUi();
        try { Dbg.log(OverlayService.this, "detectStatus=" + st + " logLen=" + logFile().length()); } catch (Throwable t) {}
        Toast.makeText(OverlayService.this, msg, Toast.LENGTH_LONG).show();
    }

    private class JsApi {
        @JavascriptInterface public void ready() {
            webReady = true;
            Dbg.log(OverlayService.this, "web ready");
            uiHandler.post(new Runnable() { public void run() { updateUi(); fitWeb(); } });
        }
        @JavascriptInterface public void setFov(final int v) {
            uiHandler.post(new Runnable() { public void run() {
                if (v >= 30 && v <= 179) { fov = v; saveCfg(); updateUi(); }
            } });
        }
        @JavascriptInterface public void setWrite(final int on) {
            uiHandler.post(new Runnable() { public void run() {
                if (on != 0) mode |= 1; else mode &= ~1;
                saveCfg(); updateUi();
            } });
        }
        @JavascriptInterface public void once() {
            uiHandler.post(new Runnable() { public void run() { triggerOneShotWrite(); } });
        }
        @JavascriptInterface public void toggle(final int bit) {
            uiHandler.post(new Runnable() { public void run() {
                if (bit == 1) {
                    mode ^= 1;
                } else if (bit == 2) {
                    if ((mode & 2) != 0) {
                        mode &= ~2;
                        detectStatus = "";
                    } else {
                        try { new FileOutputStream(logFile(), false).close(); } catch (Exception e) {}
                        mode |= 2;
                        detectStatus = "";
                    }
                }
                saveCfg();
                updateUi();
                try { Dbg.log(OverlayService.this, "toggle bit=" + bit + " mode=" + mode + " dstat=" + detectStatus); } catch (Throwable t) {}
                if (bit == 2) {
                    if ((mode & 2) != 0) {
                        try { Toast.makeText(OverlayService.this, "检测已开启，正在确认守护进程…", Toast.LENGTH_SHORT).show(); } catch (Throwable t) {}
                        try {
                            new Thread(new Runnable() { public void run() {
                                try { MainActivity.startDaemon(getApplicationContext()); } catch (Throwable t) {}
                            } }, "qsh-detect-daemon").start();
                        } catch (Throwable t) {}
                        try { uiHandler.postDelayed(new Runnable() { public void run() { toastDetectStatus(); } }, 3000); } catch (Throwable t) {}
                    } else {
                        try { exportLog(); } catch (Throwable t) {}
                        try { Toast.makeText(OverlayService.this, "检测已停止，日志已导出：Download/DSH-Go/qsh_fov_detect.csv", Toast.LENGTH_LONG).show(); } catch (Throwable t) {}
                    }
                }
            } });
        }
        @JavascriptInterface public void range(final int a, final int b) {
            uiHandler.post(new Runnable() { public void run() {
                if (a >= 1 && a <= 179 && b >= 1 && b <= 179) { gmin = a; gmax = b; saveCfg(); updateUi(); }
            } });
        }
        @JavascriptInterface public void setScheme(final int v) {
            uiHandler.post(new Runnable() { public void run() {
                scheme = (v == 1) ? 1 : 0;
                saveCfg();
                updateUi();
                try { Dbg.log(OverlayService.this, "scheme=" + scheme); } catch (Throwable t) {}
            } });
        }
        @JavascriptInterface public void mark() {
            uiHandler.post(new Runnable() { public void run() {
                if ((mode & 2) == 0) { Toast.makeText(OverlayService.this, "请先开启检测", Toast.LENGTH_SHORT).show(); return; }
                try {
                    FileOutputStream out = new FileOutputStream(logFile(), true);
                    out.write(("MARK," + System.currentTimeMillis() + "\n").getBytes());
                    out.close();
                    Toast.makeText(OverlayService.this, "已标记", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {}
            } });
        }
        @JavascriptInterface public void exportLog() {
            uiHandler.post(new Runnable() { public void run() {
                OverlayService.this.exportLog();
                Toast.makeText(OverlayService.this, "日志已导出到 Download/DSH-Go", Toast.LENGTH_SHORT).show();
            } });
        }
        @JavascriptInterface public void minimize() {
            uiHandler.post(new Runnable() { public void run() { hidePanel(); } });
        }
        @JavascriptInterface public void setHeight(final int h) {
            uiHandler.post(new Runnable() { public void run() {
                if (web == null) return;
                int hdp = Math.max(160, Math.min(700, h + 6));
                android.view.ViewGroup.LayoutParams lp = web.getLayoutParams();
                if (lp != null) { lp.height = dp(hdp); web.setLayoutParams(lp); }
            } });
        }
        @JavascriptInterface public void setBall(final int i) {
            uiHandler.post(new Runnable() { public void run() {
                ballStyle = Math.max(0, Math.min(3, i));
                getSharedPreferences("qsh", MODE_PRIVATE).edit().putInt("ball", ballStyle).apply();
                applyBallStyle();
            } });
        }
        @JavascriptInterface public void setAnim(final int i) {
            uiHandler.post(new Runnable() { public void run() {
                animStyle = Math.max(0, Math.min(3, i));
                getSharedPreferences("qsh", MODE_PRIVATE).edit().putInt("anim", animStyle).apply();
                if (!panelAttached) startBallPulse(); else stopBallPulse();
            } });
        }
        @JavascriptInterface public void setSecure(final int on) {
            uiHandler.post(new Runnable() { public void run() {
                secure = on != 0;
                getSharedPreferences("qsh", MODE_PRIVATE).edit().putBoolean("secure", secure).apply();
                Dbg.log(OverlayService.this, "setSecure=" + secure);
                applySecure();
                updateUi();
                Toast.makeText(OverlayService.this,
                        secure ? "已开启防录制 / 防截屏" : "已关闭防录制 / 防截屏",
                        Toast.LENGTH_SHORT).show();
            } });
        }
        @JavascriptInterface public void closeBall() {
            uiHandler.post(new Runnable() { public void run() { stopSelf(); } });
        }
        @JavascriptInterface public void exitApp() {
            uiHandler.post(new Runnable() { public void run() { exitAppNow(); } });
        }
    }

    // 彻底退出：写入关闭、守护进程杀掉、悬浮窗与进程一并结束
    private void exitAppNow() {
        Dbg.log(this, "exitApp");
        try { mode = 0; saveCfg(); } catch (Throwable t) {}
        try { Runtime.getRuntime().exec(new String[]{"su", "-c", "kill $(pidof qsh_fovd) 2>/dev/null"}); } catch (Throwable t) {}
        try { uiHandler.removeCallbacks(uiTick); } catch (Throwable t) {}
        try { removePanel(); } catch (Throwable t) {}
        if (ball != null) {
            try { wm.removeView(ball); } catch (Throwable t) {}
            ball = null;
        }
        try { stopForeground(true); } catch (Throwable t) {}
        stopSelf();
        uiHandler.postDelayed(new Runnable() {
            public void run() { android.os.Process.killProcess(android.os.Process.myPid()); }
        }, 250);
    }

    private final Runnable uiTick = new Runnable() {
        public void run() {
            if (panel == null) return;
            updateUi();
            uiHandler.postDelayed(this, 800);
        }
    };

    private void startUiTick() {
        uiHandler.removeCallbacks(uiTick);
        uiHandler.postDelayed(uiTick, 400);
    }

    private void updateUi() {
        if (valueText != null) valueText.setText(String.valueOf(fov));
        if (dial != null) dial.setValue(fov);
        if (statusPill != null) {
            int m = mode & 3;
            String txt;
            int color;
            if (m == 0) { txt = "已关闭"; color = Theme.SUB; }
            else if (m == 1) { txt = "写入中"; color = Theme.OK; }
            else if (m == 2) { txt = "检测中"; color = Theme.ACCENT; }
            else { txt = "写入 + 检测"; color = Theme.WARN; }
            statusPill.setText(txt);
            statusPill.setTextColor(color);
            GradientDrawable pg = round((color & 0x00FFFFFF) | 0x22000000, 9);
            statusPill.setBackgroundDrawable(pg);
        }
        if (detectBtn != null) detectBtn.setText((mode & 2) != 0 ? "停止检测" : "开始检测");
        if (writeBtn != null) {
            boolean on = (mode & 1) != 0;
            writeBtn.setText(Theme.STYLE == 1 ? (on ? "写✓" : "写") : (on ? "● 写入已开启" : "○ 写入已关闭"));
            GradientDrawable wb = round(on ? ((Theme.ACCENT & 0x00FFFFFF) | 0x33000000) : Theme.FIELD, 14);
            writeBtn.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), wb, null));
            writeBtn.setTextColor(on ? Theme.TEXT : Theme.SUB);
        }
        if (segWrite != null) {
            boolean on = (mode & 1) != 0;
            if (Theme.STYLE == 3) {
                GradientDrawable wb = round(on ? 0xF2FFFFFF : 0x00000000, 18);
                segWrite.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), wb, null));
                segWrite.setTextColor(on ? 0xFF0B1220 : Theme.TEXT);
            } else {
                segWrite.setText(on ? "写入 · 开" : "写入 · 关");
                GradientDrawable wb = round(on ? ((Theme.ACCENT & 0x00FFFFFF) | 0x44000000) : Theme.FIELD, 16);
                segWrite.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), wb, null));
                segWrite.setTextColor(on ? Theme.TEXT : Theme.SUB);
            }
        }
        if (segDetect != null) {
            boolean on = (mode & 2) != 0;
            if (Theme.STYLE == 3) {
                GradientDrawable db = round(on ? 0xF2FFFFFF : 0x00000000, 18);
                segDetect.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), db, null));
                segDetect.setTextColor(on ? 0xFF0B1220 : Theme.TEXT);
            } else {
                segDetect.setText(on ? "检测 · 开" : "检测 · 关");
                GradientDrawable db = round(on ? ((Theme.ACCENT & 0x00FFFFFF) | 0x44000000) : Theme.FIELD, 16);
                segDetect.setBackgroundDrawable(new RippleDrawable(ColorStateList.valueOf(Theme.RIPPLE), db, null));
                segDetect.setTextColor(on ? Theme.TEXT : Theme.SUB);
            }
        }
        if (sw != null && sw.isChecked() != ((mode & 1) != 0)) {
            syncing = true;
            sw.setChecked((mode & 1) != 0);
            syncing = false;
        }
        if (web != null && webReady) {
            String ds = ((mode & 2) != 0) ? detectStatus : "";
            String js = "qshUpdate({\"fov\":" + fov + ",\"mode\":" + mode + ",\"gmin\":" + gmin
                    + ",\"gmax\":" + gmax + ",\"scheme\":" + scheme
                    + ",\"secure\":" + (secure ? 1 : 0)
                    + ",\"dstat\":\"" + ds + "\"})";
            try { web.evaluateJavascript(js, null); } catch (Exception e) {}
            try { web.evaluateJavascript("window.qshPrefs&&qshPrefs(" + ballStyle + "," + animStyle + ")", null); } catch (Exception e) {}
        }
    }

    private void removePanel() {
        hidePanel();
        if (web != null) {
            try { web.destroy(); } catch (Exception e) {}
            web = null;
        }
        if (panel != null) {
            try { if (panelAttached) wm.removeView(panel); } catch (Exception e) {}
            panel = null;
        }
        panelLp = null;
        webReady = false;
    }

    private void hidePanel() {
        try { uiHandler.removeCallbacks(uiTick); } catch (Throwable t) {}
        if (panel != null && panelAttached) {
            if (web != null) { try { web.onPause(); } catch (Throwable t) {} }
            try { wm.removeView(panel); } catch (Exception e) {}
        }
        panelAttached = false;
        startBallPulse();
        updateBallFlow();
    }

    @Override
    public void onDestroy() {
        removePanel();
        if (ball != null) {
            try { wm.removeView(ball); } catch (Exception e) {}
            ball = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) { return null; }
}
