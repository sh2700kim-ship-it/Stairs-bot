package com.stairsbot;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;

/** 접근성 서비스로 손가락 탭을 흉내냄 (계단 봇: 버튼 하나를 holdMs 동안 누름) */
public class TouchService extends AccessibilityService {
    static volatile TouchService I;
    private final Handler h = new Handler(Looper.getMainLooper());
    private volatile boolean busy = false;
    private volatile long doneAt = 0;

    @Override protected void onServiceConnected() { I = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent e) {}
    @Override public void onInterrupt() {}
    @Override public void onDestroy() { I = null; super.onDestroy(); }

    public volatile int nDone = 0, nCancel = 0, nFail = 0;   // 탭 결과 (끝남/취소/보내기 실패)
    public boolean busy() { return busy; }
    public long doneAt() { return doneAt; }

    /** 보너스 연타: (cx,cy) 주변에 손가락 n개로 동시에 짧게 탭 (한 번에 여러 번 누른 효과) */
    public void multiTap(float cx, float cy, float spread, int n, long ms) {
        busy = true;
        h.post(() -> {
            int m = Math.max(1, Math.min(n, GestureDescription.getMaxStrokeCount()));
            GestureDescription.Builder b = new GestureDescription.Builder();
            for (int i = 0; i < m; i++) {
                double a = 2 * Math.PI * i / m;
                float x = (float) (cx + spread * Math.cos(a) * ((i % 2) == 0 ? 1.0 : 0.5));
                float y = (float) (cy + spread * 0.35 * Math.sin(a));
                Path p = new Path();
                p.moveTo(x, y);
                p.lineTo(x + 0.5f, y);
                b.addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, ms)));
            }
            boolean ok = dispatchGesture(b.build(), new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gd) { busy = false; }
                @Override public void onCancelled(GestureDescription gd) { busy = false; }
            }, h);
            if (!ok) busy = false;
        });
    }

    /** (x,y) 화면 픽셀을 ms 동안 누름. 끝나면 busy=false */
    public void tap(float x, float y, long ms) {
        busy = true;
        h.post(() -> {
            Path p = new Path();
            p.moveTo(x, y);
            p.lineTo(x + 0.5f, y);
            GestureDescription g = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(1, ms))).build();
            boolean ok = dispatchGesture(g, new GestureResultCallback() {
                @Override public void onCompleted(GestureDescription gd) { nDone++; doneAt = SystemClock.elapsedRealtime(); busy = false; }
                @Override public void onCancelled(GestureDescription gd) { nCancel++; doneAt = SystemClock.elapsedRealtime(); busy = false; }
            }, h);
            if (!ok) { nFail++; busy = false; }
        });
    }
}
