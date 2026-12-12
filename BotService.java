package com.stairsbot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.stairsbot.core.StairsBot;

import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 화면 캡처 → 계단 봇 판단 → 접근성 탭. 다른 앱 위에 ▶/■, 솔로/대결, ✕ 버튼 */
public class BotService extends Service {
    static volatile boolean alive = false;

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread worker;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private LinearLayout overlay;
    private TextView status;
    private Button toggle;

    private volatile boolean running = false;
    private volatile boolean versus = false;
    private volatile boolean observe = false;   // 관찰 모드: 누르지 않고 화면만 저장 (PC 봇과 비교용)
    private volatile StairsBot bot = new StairsBot(false);
    private boolean renewBot = false;
    private int pw, ph, sw, sh, cw, ch;
    private int[] px;
    private byte[] buf;
    private int frames = 0;
    private long statT = 0;
    private double fps = 0, msOcr = 0, msStep = 0;
    private String lastLog = "";
    private int best = 0;

    // 누르기 줄 (따로 도는 스레드가 순서대로 누름)
    private final LinkedBlockingQueue<double[]> taps = new LinkedBlockingQueue<>();
    private final AtomicInteger inFlight = new AtomicInteger(0);
    private volatile double lastExec = -9;
    private volatile boolean tapperOn = true;
    private Thread tapper;

    // 보너스 연타 (따로 도는 스레드: 손가락 10개로 동시에 짧게 탭을 계속)
    private volatile boolean bonusOn = false;
    private volatile float bonusX, bonusY;
    private volatile int bonusTaps = 0;
    private double lastBonusB = -9;
    private Thread bonusThread;

    private void startBonusThread() {
        bonusThread = new Thread(() -> {
            while (tapperOn) {
                TouchService ts = TouchService.I;
                if (!bonusOn || !running || ts == null) { sleep(20); continue; }
                if (ts.busy()) { sleep(1); continue; }
                ts.multiTap(bonusX, bonusY, 0.18f * sw, 10, 12);
                bonusTaps += 10;
                sleep(2);
            }
        }, "stairs-bonus");
        bonusThread.start();
    }

    // 판 끝 직전 장면 저장 (원인 분석용): 최근 90장을 절반 크기로 들고 있다가 판이 끝나면 jpg 로 저장
    private static final int RING = 90;
    private int[][] ring = null;
    private String[] ringTxt = new String[RING];
    private int ringI = 0, ringN = 0, gameNo = 0;

    /** v1.25: 기록(로그·장면 jpg) 저장 끔 — 폰에 파일이 쌓이지 않고 매 화면 복사 작업도 없앰 */
    static final boolean SAVE_LOGS = false;

    private void ringPut(StairsBot b, double now) {
        if (!SAVE_LOGS) return;
        int hw = pw / 2, hh = ph / 2;
        if (ring == null) ring = new int[RING][hw * hh];
        int[] d = ring[ringI];
        for (int y = 0; y < hh; y++)
            for (int x = 0; x < hw; x++) d[y * hw + x] = px[(2 * y) * pw + 2 * x] | 0xFF000000;
        ringTxt[ringI] = String.format(java.util.Locale.US, "%.3f 칸%d 점수%d 줄%d %s | %s", now, b.steps, b.scoreNow, touch.qlen(), b.kind, b.dbg);
        // 판 전체 매 화면 기록 (죽기 훨씬 전에 생긴 어긋남을 녹화 영상과 맞춰 찾기 위함)
        if (b.steps > 0) {
            if (b.steps + 5 < glSteps) { gameLog.setLength(0); glPart = 0; }
            if (gameLog.length() > 3_000_000) {   // 긴 판: 앞부분을 파일로 떼어 저장 (v1.22, 전에는 지워 버림)
                final String gl = gameLog.toString(); gameLog.setLength(0);
                final String nm = "game_" + new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date()) + "_part" + (++glPart) + ".txt";
                new Thread(() -> {
                    try (java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(getExternalFilesDir(null), nm))) {
                        fo.write(gl.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    } catch (Exception e) { writeLog("판 기록 저장 실패: " + e); }
                }).start();
            }
            glSteps = b.steps;
            gameLog.append(String.format(java.util.Locale.US, "%.3f %d %d %d %s | %s\n", now, b.steps, b.scoreNow, touch.qlen(), b.frameState(), b.kind));
        }
        ringI = (ringI + 1) % RING;
        ringN = Math.min(RING, ringN + 1);
    }

    private double lastLostSave = -99;
    private int lostSaves = 0;

    private final java.util.ArrayDeque<String> tapHist = new java.util.ArrayDeque<>();
    private final StringBuilder gameLog = new StringBuilder();
    private int glSteps = 0, glPart = 0;
    private void ringSave(int steps) {
        if (!SAVE_LOGS) return;
        if (gameLog.length() > 0) {
            final String gl = gameLog.toString(); gameLog.setLength(0);
            final String nm = "game_" + new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date()) + "_" + steps + ".txt";
            new Thread(() -> {
                try (java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(getExternalFilesDir(null), nm))) {
                    fo.write(gl.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } catch (Exception e) { writeLog("판 기록 저장 실패: " + e); }
            }).start();
        }
        StringBuilder sb = new StringBuilder("마지막 탭들:");
        synchronized (tapHist) { for (String x : tapHist) sb.append("\n  ").append(x); }
        writeLog(sb.toString());
        ringSave("end_", String.valueOf(steps));
    }

    private void ringSave(String prefix, String tag) {
        if (!SAVE_LOGS) return;
        if (ring == null || ringN == 0) return;
        final int hw = pw / 2, hh = ph / 2, n = ringN, start = (ringI - ringN + RING) % RING;
        final int[][] copy = new int[n][];
        final String[] txt = new String[n];
        for (int k = 0; k < n; k++) { copy[k] = ring[(start + k) % RING].clone(); txt[k] = ringTxt[(start + k) % RING]; }
        gameNo++;
        final String name = new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date()) + "_" + tag;
        ringN = 0;
        new Thread(() -> {
            try {
                java.io.File dir = new java.io.File(getExternalFilesDir(null), prefix + name);
                if (!dir.mkdirs() && !dir.isDirectory()) { writeLog("장면 저장 실패: 폴더를 못 만듦 " + dir); return; }
                java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "frames.txt"));
                for (int k = 0; k < n; k++) {
                    android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(copy[k], hw, hh, android.graphics.Bitmap.Config.ARGB_8888);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(dir, String.format(java.util.Locale.US, "%03d.jpg", k)));
                    bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, fo);
                    fo.close();
                    bm.recycle();
                    w.write(String.format(java.util.Locale.US, "%03d %s\n", k, txt[k]));
                }
                w.close();
                writeLog("장면 저장 완료: " + prefix + name + " (" + n + "장)");
            } catch (Throwable e) {
                writeLog("장면 저장 실패: " + e);
            }
        }, "stairs-save").start();
    }

    // ── 관찰 모드: 모든 화면을 원래 크기(360 폭) jpg 로 저장 + 점수 (최대 3000장)
    private java.io.File obsDir = null;
    private java.io.Writer obsW = null;
    private int obsN = 0;
    private final java.util.concurrent.ExecutorService obsPool = java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicInteger obsPending = new java.util.concurrent.atomic.AtomicInteger(0);

    private void observeFrame(double now) {
        try {
            if (obsDir == null) {
                String name = new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date());
                obsDir = new java.io.File(getExternalFilesDir(null), "obs_" + name);
                obsDir.mkdirs();
                if (obsW != null) obsW.close();
                obsW = new java.io.FileWriter(new java.io.File(obsDir, "frames.txt"));
                obsN = 0;
            }
            int sc = com.stairsbot.core.ScoreOcr.read(px, pw, ph);
            if (obsN >= 3000) { updateStatus("관찰 저장 끝 (3000장) — ✕ 후 기록 가져오기"); return; }
            if (obsPending.get() > 3) return;              // 저장이 밀리면 이 장면은 건너뜀
            final int k = obsN++;
            final int[] copy = px.clone();
            for (int i = 0; i < copy.length; i++) copy[i] |= 0xFF000000;
            obsW.write(String.format(java.util.Locale.US, "%05d %.4f 점수%d%n", k, now, sc));
            obsPending.incrementAndGet();
            final java.io.File dir = obsDir;
            obsPool.execute(() -> {
                try {
                    android.graphics.Bitmap bm = android.graphics.Bitmap.createBitmap(copy, pw, ph, android.graphics.Bitmap.Config.ARGB_8888);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(new java.io.File(dir, String.format(java.util.Locale.US, "%05d.jpg", k)));
                    bm.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, fo);
                    fo.close();
                    bm.recycle();
                } catch (Exception ignored) {
                } finally { obsPending.decrementAndGet(); }
            });
            if (k % 30 == 0) { obsW.flush(); updateStatus("관찰 중 (누르지 않음) " + k + "장 저장, 점수 " + sc); }
        } catch (java.io.IOException e) {
            updateStatus("관찰 저장 오류 " + e);
        }
    }

    private java.io.Writer logW = null;
    private long logFlushT = 0;

    @Override public IBinder onBind(Intent i) { return null; }

    private static double nowS() { return SystemClock.elapsedRealtimeNanos() / 1e9; }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || projection != null) return START_NOT_STICKY;
        startForegroundNow();
        int code = intent.getIntExtra("code", 0);
        Intent data = intent.getParcelableExtra("data");
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(code, data);
        if (!SAVE_LOGS) new Thread(this::clearOldLogs).start();   // 예전 기록 파일 정리 (앱 전용 폴더만)
        if (projection == null) { stopSelf(); return START_NOT_STICKY; }
        worker = new HandlerThread("stairs");
        worker.start();
        Handler wh = new Handler(worker.getLooper());
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { main.post(BotService.this::stopSelf); }
        }, main);

        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        sw = dm.widthPixels;
        sh = dm.heightPixels;
        // PC 봇의 작업 화면과 같은 폭 360 으로 받음
        // 화면을 2배(720 폭)로 받아서 2x2 평균으로 360 폭으로 줄임 (PC 봇처럼 부드럽게 줄여야 도트 계단 모양이 안 깨짐)
        pw = 360;
        ph = Math.round(sh * (float) pw / sw);
        cw = pw * 2; ch = ph * 2;
        px = new int[pw * ph];
        reader = ImageReader.newInstance(cw, ch, PixelFormat.RGBA_8888, 3);
        vd = projection.createVirtualDisplay("stairsbot", cw, ch, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, wh);
        reader.setOnImageAvailableListener(r -> onFrame(), wh);
        SharedPreferences sp = getSharedPreferences("stairs", MODE_PRIVATE);
        StairsBot.startFacing = sp.getInt("startFacing", -1);
        best = sp.getInt("best", 0);
        startTapper();
        startBonusThread();
        showOverlay();
        alive = true;
        return START_NOT_STICKY;
    }

    private void startForegroundNow() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel("stairs", "계단 봇", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "stairs")
                .setContentTitle("계단 봇 실행 중")
                .setContentText("화면 왼쪽 위 ▶ 버튼으로 시작/정지")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .build();
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        else startForeground(1, n);
    }

    // ── 누르기 스레드 (PC 봇 tapper 와 같음: 누름 40ms, 간격 35ms, 방향전환 연타는 70ms 더)
    private void startTapper() {
        tapper = new Thread(() -> {
            double[] last = null;
            while (tapperOn) {
                double[] t;
                try { t = taps.poll(200, TimeUnit.MILLISECONDS); } catch (InterruptedException e) { break; }
                if (t == null) continue;
                try {
                    TouchService ts = TouchService.I;
                    if (ts == null || !running) continue;
                    boolean same = last != null && last[0] == t[0];
                    // PC 봇과 똑같은 간격: 같은 버튼이면 (방향전환 연타 0.07초 / 오르기 0.005초), 다른 버튼으로 옮기면 0.05초
                    sleep(same ? (t[3] > 0 ? StairsBot.TURN_GAP_MS : 5) : 50);
                    int c0 = ts.nCancel, f0 = ts.nFail;
                    ts.tap((float) (t[0] * sw), (float) (t[1] * sh), (long) t[2]);
                    long t0 = SystemClock.elapsedRealtime();
                    sleep(5);
                    while (ts.busy() && SystemClock.elapsedRealtime() - t0 < 600) sleep(2);
                    long lat = SystemClock.elapsedRealtime() - t0;
                    String res = ts.nCancel != c0 ? "취소" : ts.nFail != f0 ? "실패" : ts.busy() ? "응답없음" : "ok";
                    synchronized (tapHist) {
                        tapHist.addLast(String.format(java.util.Locale.US, "%.3f %s %s %dms", nowS(), t[3] > 0 ? "돌기" : "오르기", res, lat));
                        while (tapHist.size() > 30) tapHist.removeFirst();
                    }
                    if (!res.equals("ok") || lat > 200) writeLog("탭 이상: " + (t[3] > 0 ? "돌기" : "오르기") + " " + res + " " + lat + "ms");
                    lastExec = nowS();
                    last = t;
                    sleep(StairsBot.TAP_GAP_MS);
                } finally {
                    inFlight.decrementAndGet();
                }
            }
        }, "stairs-tap");
        tapper.start();
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    private void clearTaps() {
        double[] t;
        while ((t = taps.poll()) != null) inFlight.decrementAndGet();
    }

    private final StairsBot.Touch touch = new StairsBot.Touch() {
        @Override public void tap(double fx, double fy, int holdMs, boolean turn) {
            inFlight.incrementAndGet();
            taps.add(new double[]{fx, fy, holdMs, turn ? 1 : 0});
        }
        @Override public int qlen() { return Math.max(0, inFlight.get()); }
        @Override public double lastExec() { return lastExec; }
    };

    private void clearOldLogs() {
        java.io.File dir = getExternalFilesDir(null);
        if (dir != null) delTree(dir, false);
    }
    private static void delTree(java.io.File f, boolean self) {
        java.io.File[] ch = f.listFiles();
        if (ch != null) for (java.io.File c : ch) delTree(c, true);
        if (self) f.delete();
    }

    /** 기록: 폰의 Android/data/com.stairsbot/files/stairs_*.txt (PC 의 pull_stairs_log.bat 로 가져감) */
    private synchronized void writeLog(String s) {
        if (!SAVE_LOGS) return;
        try {
            if (logW == null) {
                java.io.File dir = getExternalFilesDir(null);
                if (dir == null) return;
                String name = new java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(new java.util.Date());
                logW = new java.io.BufferedWriter(new java.io.FileWriter(new java.io.File(dir, "stairs_" + name + ".txt")), 1 << 16);
            }
            logW.write(String.format(java.util.Locale.US, "%.3f %s\n", nowS(), s));
            long t = SystemClock.elapsedRealtime();
            if (t - logFlushT > 1000) { logW.flush(); logFlushT = t; }
        } catch (java.io.IOException e) {
            logW = null;
        }
    }

    // ── 매 프레임
    private void onFrame() {
        Image img;
        try { img = reader.acquireLatestImage(); } catch (RuntimeException e) { return; }
        if (img == null) return;
        try {
            Image.Plane p = img.getPlanes()[0];
            ByteBuffer bb = p.getBuffer();
            int rs = p.getRowStride(), ps = p.getPixelStride();
            int need = bb.remaining();
            if (buf == null || buf.length < need) buf = new byte[need];
            bb.get(buf, 0, need);
            for (int y = 0; y < ph; y++) {
                int o0 = (2 * y) * rs, o1 = o0 + rs, q = y * pw;
                for (int x = 0; x < pw; x++, o0 += 2 * ps, o1 += 2 * ps) {
                    int r = (buf[o0] & 255) + (buf[o0 + ps] & 255) + (buf[o1] & 255) + (buf[o1 + ps] & 255);
                    int g = (buf[o0 + 1] & 255) + (buf[o0 + ps + 1] & 255) + (buf[o1 + 1] & 255) + (buf[o1 + ps + 1] & 255);
                    int b = (buf[o0 + 2] & 255) + (buf[o0 + ps + 2] & 255) + (buf[o1 + 2] & 255) + (buf[o1 + ps + 2] & 255);
                    px[q + x] = (((r + 2) >> 2) << 16) | (((g + 2) >> 2) << 8) | ((b + 2) >> 2);
                }
            }
        } finally {
            img.close();
        }
        TouchService ts = TouchService.I;
        if (!running || ts == null) {
            updateStatus(ts == null ? "접근성 권한 필요" : "정지됨 (▶ 눌러 시작)");
            return;
        }
        double now = nowS();
        StairsBot b = bot;
        if (observe) { observeFrame(now); return; }
        // ── 보너스: 게임 오버 화면의 활성 B 버튼 누르기 → 보너스 화면이면 BONUS 버튼 연타
        if (StairsBot.isBonus(px, pw, ph)) {
            b.bonusUntil = now + 1.5;
            clearTaps();
            bonusX = 0.5f * sw; bonusY = 0.84f * sh;
            bonusOn = true;
            frames++;
            long t = SystemClock.elapsedRealtime();
            if (t - statT > 700) { statT = t; frames = 0; updateStatus("보너스 연타 중 (" + bonusTaps + "번)"); }
            return;
        }
        if (bonusOn) { bonusOn = false; writeLog("보너스 연타 " + bonusTaps + "번"); }
        if (b.kind.startsWith("게임 화면 아님") && now - lastBonusB > 2.0) {
            double[] bp = StairsBot.findBonusB(px, pw, ph);
            if (bp != null) {
                lastBonusB = now;
                clearTaps();
                ts.tap((float) (bp[0] * sw / pw), (float) (bp[1] * sh / ph), 60);
                writeLog("보너스 B 버튼 누름");
                lastLog = "보너스 B 버튼 누름";
                return;
            }
        }
        long tA = System.nanoTime();
        b.scoreNow = com.stairsbot.core.ScoreOcr.fixWithSteps(com.stairsbot.core.ScoreOcr.read(px, pw, ph), b.steps);
        long tB = System.nanoTime();
        int before = b.steps;
        try {
            b.step(px, pw, ph, now, touch);
        } catch (RuntimeException e) {
            writeLog("오류 " + e);
            b.reset();
        }
        long tC = System.nanoTime();
        msOcr = 0.9 * msOcr + 0.1 * (tB - tA) / 1e6;
        msStep = 0.9 * msStep + 0.1 * (tC - tB) / 1e6;
        if (b.kind.startsWith("게임 화면 아님")) clearTaps();
        if (!b.kind.startsWith("게임 화면 아님") || b.ended != null) ringPut(b, now);
        if (b.lostPx > 0) {
            // 위치를 크게 놓쳤던 순간: 직전 장면들을 따로 저장 (5초에 한 번, 판마다 최대 20번)
            if (now - lastLostSave > 5 && lostSaves < 20) {
                ringSave("lost_", b.steps + "_" + b.lostPx + "px");
                lastLostSave = now; lostSaves++;
            }
            b.lostPx = 0;
        }
        if (b.ended != null) {
            int n = b.ended;
            lostSaves = 0;
            ringSave(n);
            b.ended = null;
            if (n > best) best = n;
            renewBot = true;     // 판이 끝날 때마다 봇을 새로 만들어 이전 판 상태를 모두 비움
            getSharedPreferences("stairs", MODE_PRIVATE).edit().putInt("best", best).apply();
        }
        if (renewBot && b.ended == null) { renewBot = false; bot = newBot(); }
        if (b.startFacingChanged) {
            b.startFacingChanged = false;
            getSharedPreferences("stairs", MODE_PRIVATE).edit().putInt("startFacing", StairsBot.startFacing).apply();
        }
        if (SAVE_LOGS && b.steps != before) writeLog("칸 " + b.steps + " 점수 " + b.scoreNow + " " + b.kind);
        frames++;
        long t = SystemClock.elapsedRealtime();
        if (t - statT > 700) {
            fps = frames * 1000.0 / Math.max(1, t - statT);
            frames = 0; statT = t;
            updateStatus(String.format(java.util.Locale.KOREA, "%.0ffps %d칸 최고%d", fps, b.steps, best));
            if (SAVE_LOGS) writeLog(String.format(java.util.Locale.US, "속도 %.0ffps 점수읽기 %.1fms 판단 %.1fms (계단찾기 %.1f 카메라 %.1f) 모양%d개 줄%d",
                    fps, msOcr, msStep, b.V.msMatch, b.V.msShift, b.V.bank.size(), touch.qlen()));
        }
    }

    private void updateStatus(String s) {
        main.post(() -> { if (status != null) status.setText(s); });
    }

    private StairsBot newBot() {
        StairsBot b = new StairsBot(versus);
        b.log = s -> { lastLog = s; writeLog(s); };
        return b;
    }

    // ── 다른 앱 위 버튼 (화면 맨 위)
    private void showOverlay() {
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.HORIZONTAL);
        overlay.setBackgroundColor(0x99000000);
        overlay.setPadding(8, 4, 8, 4);
        toggle = new Button(this);
        toggle.setText("▶");
        toggle.setOnClickListener(v -> {
            running = !running;
            toggle.setText(running ? "■" : "▶");
            clearTaps();
            if (running) bot = newBot();
        });
        Button mode = new Button(this);
        mode.setText("솔로");
        mode.setOnClickListener(v -> {
            // 솔로 → 대결 → 관찰 → 솔로
            versus = !versus; observe = false;     // v1.25: 솔로 ↔ 대결 (관찰 모드 뺌)
            mode.setText(observe ? "관찰" : versus ? "대결" : "솔로");
            clearTaps();
            bot = newBot();
            obsDir = null;
        });
        Button close = new Button(this);
        close.setText("✕");
        close.setOnClickListener(v -> stopSelf());
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setTextSize(11);
        status.setPadding(12, 0, 12, 0);
        status.setMaxWidth((int) (sw * 0.40));
        status.setMaxLines(1);
        status.setSingleLine(true);
        status.setEllipsize(android.text.TextUtils.TruncateAt.END);
        status.setText("정지됨 (▶ 눌러 시작)");
        overlay.addView(toggle);
        overlay.addView(mode);
        overlay.addView(close);
        overlay.addView(status);

        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 10;
        lp.y = 10;
        // 글자 부분을 끌어서 위치 옮기기 (계단·버튼·점수를 가리지 않는 맨 위에 두세요)
        status.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy;
            @Override public boolean onTouch(View v, MotionEvent e) {
                if (e.getAction() == MotionEvent.ACTION_DOWN) { sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; return true; }
                if (e.getAction() == MotionEvent.ACTION_MOVE) {
                    lp.x = ox + (int) (e.getRawX() - sx); lp.y = oy + (int) (e.getRawY() - sy);
                    wm.updateViewLayout(overlay, lp);
                    return true;
                }
                return false;
            }
        });
        wm.addView(overlay, lp);
    }

    @Override
    public void onDestroy() {
        alive = false;
        running = false;
        tapperOn = false;
        clearTaps();
        try { if (logW != null) logW.close(); } catch (java.io.IOException ignored) {}
        try { if (obsW != null) obsW.close(); } catch (java.io.IOException ignored) {}
        try { if (overlay != null) wm.removeView(overlay); } catch (RuntimeException ignored) {}
        if (vd != null) vd.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        if (worker != null) worker.quitSafely();
        super.onDestroy();
    }
}
