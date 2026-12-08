package com.stairsbot.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 계단 찾기 + 카메라 이동량 (PC 봇 stair_track.py Vision 을 옮김).
 *  폰에서 빠르게: 계단 모양 비교는 절반 크기로 훑고, 후보 자리만 원래 크기로 정확히 다시 계산 */
public final class StairsVision {
    public static final int WW = 360;
    public static final double DX = 55, DY = 30;
    public static final double FX = 0.497, FY = 0.640;
    public static final double HIDE_DX = 60, HIDE_UP = 190, HIDE_DN = 40;
    public static final double START_X = 0.46;
    public static final double THR = 0.72;
    static final int TH = StairsData.TH, TW = StairsData.TW;      // 28 x 53
    static final int HTH = TH / 2, HTW = TW / 2;                   // 14 x 26 (절반)

    public int W, H;
    public float[] g;            // 흑백 H*W (작업 화면 폭 360)
    public float[] r;            // 계단다움 H*W (-1 = 모름)
    public final List<double[]> blocks = new ArrayList<>();     // {x, y, v}

    // 계단 모양들
    public final List<float[]> bank = new ArrayList<>();
    private final List<float[]> bankH = new ArrayList<>();     // 절반 크기 (0 평균, 길이 1)
    private final List<float[]> bankF = new ArrayList<>();     // 원래 크기 (0 평균, 길이 1)
    public final List<Integer> used = new ArrayList<>();
    public int nowI = 0;
    public List<float[]> extra = new ArrayList<>();             // 이벤트 계단 모양 (분홍/금색)
    private final List<float[]> extraH = new ArrayList<>(), extraF = new ArrayList<>();
    private List<float[]> extraSrc = null;

    public StairsVision(float[] T) {
        bank.add(T.clone());
        bankH.add(half(T));
        bankF.add(norm(T.clone()));
        used.add(0);
    }

    // ── 화면 → 흑백 360 폭 (면적 평균)
    private float[] gy;

    public void work(int[] px, int pw, int ph) {
        W = WW;
        H = (int) Math.round(ph * (double) WW / pw);
        if (g == null || g.length != W * H) { g = new float[W * H]; r = new float[W * H]; }
        float[] dst = (pw == W && ph == H) ? g : (gy != null && gy.length == pw * ph ? gy : (gy = new float[pw * ph]));
        for (int i = 0; i < pw * ph; i++) {
            int c = px[i];
            dst[i] = (((c >> 16) & 255) * 4899 + ((c >> 8) & 255) * 9617 + (c & 255) * 1868 + 8192) >> 14;
        }
        if (dst != g) areaResize(gy, pw, ph, g, W, H);
    }

    static void areaResize(float[] src, int sw, int sh, float[] dst, int dw, int dh) {
        double fx = (double) sw / dw, fy = (double) sh / dh;
        float[] tmp = new float[dw * sh];
        for (int y = 0; y < sh; y++) {
            int o = y * sw;
            for (int x = 0; x < dw; x++) {
                double a = x * fx, b = a + fx, s = 0;
                int i0 = (int) a, i1 = (int) Math.ceil(b);
                for (int i = i0; i < i1 && i < sw; i++) {
                    double w = Math.min(b, i + 1) - Math.max(a, i);
                    if (w > 0) s += w * src[o + i];
                }
                tmp[y * dw + x] = (float) (s / fx);
            }
        }
        for (int x = 0; x < dw; x++) {
            for (int y = 0; y < dh; y++) {
                double a = y * fy, b = a + fy, s = 0;
                int i0 = (int) a, i1 = (int) Math.ceil(b);
                for (int i = i0; i < i1 && i < sh; i++) {
                    double w = Math.min(b, i + 1) - Math.max(a, i);
                    if (w > 0) s += w * tmp[i * dw + x];
                }
                dst[y * dw + x] = (float) (s / fy);
            }
        }
    }

    static float[] norm(float[] t) {
        double m = 0;
        for (float v : t) m += v;
        m /= t.length;
        double ss = 0;
        for (int i = 0; i < t.length; i++) { t[i] -= m; ss += t[i] * t[i]; }
        double n = Math.sqrt(ss);
        if (n > 0) for (int i = 0; i < t.length; i++) t[i] /= n;
        return t;
    }

    /** 28x53 모양 → 절반 14x26 (앞 52열 2x2 평균), 0 평균·길이 1 */
    static float[] half(float[] T) {
        float[] h = new float[HTH * HTW];
        for (int y = 0; y < HTH; y++)
            for (int x = 0; x < HTW; x++) {
                int a = (2 * y) * TW + 2 * x;
                h[y * HTW + x] = 0.25f * (T[a] + T[a + 1] + T[a + TW] + T[a + TW + 1]);
            }
        return norm(h);
    }

    public void setExtra(List<float[]> ex) {
        if (ex == extraSrc) return;
        extraSrc = ex;
        extra = ex;
        extraH.clear(); extraF.clear();
        for (float[] t : ex) { extraH.add(half(t)); extraF.add(norm(t.clone())); }
    }

    // ── 계단 찾기
    private float[] g2, r2;
    private double[] i1, i2;
    private int W2, H2;
    private int ya, yb;
    public double shiftX, shiftY;

    /** 반환: 카메라 이동량 {dx, dy} */
    public double msMatch, msShift;      // 처리 시간 (폰 속도 확인용)

    public double[] update() {
        long t0 = System.nanoTime();
        match();
        long t1 = System.nanoTime();
        double[] s = shift();
        long t2 = System.nanoTime();
        msMatch = 0.9 * msMatch + 0.1 * (t1 - t0) / 1e6;
        msShift = 0.9 * msShift + 0.1 * (t2 - t1) / 1e6;
        return s;
    }

    /** 계단 찾기만 다시 (모양을 새로 배운 직후) */
    public void match() {
        nowI++;
        ya = (int) (0.08 * H);
        yb = (int) (0.78 * H);
        // 절반 크기 흑백 + 적분 영상
        W2 = W / 2; H2 = H / 2;
        if (g2 == null || g2.length != W2 * H2) { g2 = new float[W2 * H2]; r2 = new float[W2 * H2]; i1 = new double[(W2 + 1) * (H2 + 1)]; i2 = new double[(W2 + 1) * (H2 + 1)]; }
        for (int y = 0; y < H2; y++)
            for (int x = 0; x < W2; x++) {
                int a = (2 * y) * W + 2 * x;
                g2[y * W2 + x] = 0.25f * (g[a] + g[a + 1] + g[a + W] + g[a + W + 1]);
            }
        for (int y = 0; y < H2; y++) {
            double s1 = 0, s2 = 0;
            for (int x = 0; x < W2; x++) {
                double v = g2[y * W2 + x];
                s1 += v; s2 += v * v;
                i1[(y + 1) * (W2 + 1) + x + 1] = i1[y * (W2 + 1) + x + 1] + s1;
                i2[(y + 1) * (W2 + 1) + x + 1] = i2[y * (W2 + 1) + x + 1] + s2;
            }
        }
        Arrays.fill(r2, -1f);
        // 쓸 모양 고르기 (PC 와 같은 규칙: 오래 안 쓰인 모양은 건너뜀)
        List<float[]> useH = new ArrayList<>(), useF = new ArrayList<>();
        List<Integer> useIdx = new ArrayList<>();
        for (int k = 0; k < extraH.size(); k++) { useH.add(extraH.get(k)); useF.add(extraF.get(k)); useIdx.add(-1); }
        while (used.size() < bank.size()) used.add(0);
        for (int i = 0; i < bank.size(); i++) {
            if (i > 0 && nowI - used.get(i) > 150) continue;
            if (i == 0 && bank.size() > 1 && nowI - used.get(0) > 150 && nowI % 30 != 0) continue;
            useH.add(bankH.get(i)); useF.add(bankF.get(i)); useIdx.add(i);
        }
        int hya = ya / 2, hyb = yb / 2;
        double[] tmax = new double[useH.size()];
        Arrays.fill(tmax, -1);
        final int n = HTH * HTW;
        final int nT = useH.size();
        final double[][] tmaxT = new double[NT][nT];
        for (double[] tm : tmaxT) Arrays.fill(tm, -1);
        final List<float[]> useHf = useH;
        final int fya = hya, fyb = hyb;
        // 폰에서 빠르게: ① 2칸 간격으로만 대충 계산 → ② 값이 큰 곳 주변만 빠짐없이 계산
        //  (계단 칸 모양은 크고 뚜렷해서 2칸 간격 안에서도 0.45 넘게 잡힘. 나머지 자리는 0.45 아래로만 채워 근거로 안 씀)
        if (done2 == null || done2.length != W2 * H2) done2 = new boolean[W2 * H2];
        Arrays.fill(done2, false);
        Runnable[] jobs = new Runnable[NT];
        for (int ti = 0; ti < NT; ti++) {
            final int tid = ti;
            jobs[ti] = () -> {
                for (int hy = fya + 2 * tid; hy < fyb; hy += 2 * NT) nccRow(hy, useHf, tmaxT[tid], n, 2, 0, W2);
            };
        }
        runAll(jobs);
        // 큰 값 주변 (±2) 을 촘촘히
        final List<int[]> spots = new ArrayList<>();
        for (int hy = fya; hy < fyb; hy += 2)
            for (int hx = HTW / 2; hx < W2; hx += 2)
                if (r2[hy * W2 + hx] > SPOT) spots.add(new int[]{hx, hy});
        for (int[] sp : spots)
            for (int yy = Math.max(fya, sp[1] - 2); yy <= Math.min(fyb - 1, sp[1] + 2); yy++)
                for (int xx = Math.max(0, sp[0] - 2); xx <= Math.min(W2 - 1, sp[0] + 2); xx++)
                    done2[yy * W2 + xx] = true;     // 계산할 자리 표시
        for (int ti = 0; ti < NT; ti++) {
            final int tid = ti;
            jobs[ti] = () -> {
                for (int hy = fya + tid; hy < fyb; hy += NT) nccRowMarked(hy, useHf, tmaxT[tid], n);
            };
        }
        runAll(jobs);
        // 나머지 자리: 가까운 대충 값 (최대 0.45)
        for (int hy = fya; hy < fyb; hy++)
            for (int hx = 0; hx < W2; hx++) {
                int i = hy * W2 + hx;
                if (done2[i] || ((hy - fya) % 2 == 0 && (hx - HTW / 2) % 2 == 0 && hx >= HTW / 2)) continue;
                int cy = fya + ((hy - fya) / 2) * 2, cx = HTW / 2 + Math.max(0, (hx - HTW / 2) / 2) * 2;
                cx = Math.min(cx, W2 - 1);
                float cv = r2[cy * W2 + cx];
                r2[i] = cv < -0.99f ? -1f : Math.min(cv, SPOT);
            }
        for (double[] tm : tmaxT) for (int k = 0; k < nT; k++) tmax[k] = Math.max(tmax[k], tm[k]);
        for (int k = 0; k < useIdx.size(); k++) {
            int bi = useIdx.get(k);
            if (bi >= 0 && tmax[k] > THR) used.set(bi, nowI);
        }
        // 원래 크기로 펼치기 (가까운 절반 칸 값)
        Arrays.fill(r, -1f);
        for (int y = ya; y < yb; y++) {
            int hy = y / 2;
            if (hy >= H2) break;
            for (int x = 0; x < W; x++) {
                int hx = Math.min(W2 - 1, x / 2);
                r[y * W + x] = r2[hy * W2 + hx];
            }
        }
        // 후보(절반 크기 극대점)만 원래 크기로 정확히 다시 계산
        blocks.clear();
        List<double[]> cand = new ArrayList<>();
        for (int hy = hya; hy < hyb; hy++)
            for (int hx = 0; hx < W2; hx++) {
                float v = r2[hy * W2 + hx];
                if (v < CAND) continue;
                boolean mx = true;
                for (int yy = Math.max(0, hy - 4); yy <= Math.min(H2 - 1, hy + 4) && mx; yy++)
                    for (int xx = Math.max(0, hx - 6); xx <= Math.min(W2 - 1, hx + 6); xx++)
                        if (r2[yy * W2 + xx] > v) { mx = false; break; }
                if (mx) cand.add(new double[]{hx, hy, v});
            }
        for (double[] c : cand) {
            int cx = (int) c[0] * 2, cy = (int) c[1] * 2;
            double bv = -1; int bx = cx, by = cy;
            for (int y = cy - RF; y <= cy + RF; y++)
                for (int x = cx - RF; x <= cx + RF; x++) {
                    if (y < ya || y >= yb) continue;
                    double v = fullNcc(x, y, useF);
                    if (v <= -1) continue;
                    r[y * W + x] = (float) v;
                    if (v > bv) { bv = v; bx = x; by = y; }
                }
            if (bv > THR) blocks.add(new double[]{bx, by, bv});
        }
        // 가까운 극대점 정리 (PC: 15x25 범위 최댓값만)
        blocks.sort((a, b) -> Double.compare(b[2], a[2]));
        List<double[]> keep = new ArrayList<>();
        for (double[] b : blocks) {
            boolean ok = true;
            for (double[] k : keep) if (Math.abs(k[0] - b[0]) <= 12 && Math.abs(k[1] - b[1]) <= 7) { ok = false; break; }
            if (ok) keep.add(b);
        }
        blocks.clear();
        blocks.addAll(keep);
    }

    public static float SPOT = 0.35f;   // 대충 계산 값이 이보다 크면 주변을 촘촘히
    public static double CAND = 0.45;   // 정밀 계산할 후보 기준
    public static int RF = 2;     // 후보 주변 정밀 계산 범위 (±px)
    static final int NT = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()));
    private static final java.util.concurrent.ExecutorService POOL = java.util.concurrent.Executors.newFixedThreadPool(NT, r -> {
        Thread t = new Thread(r, "stairs-ncc");
        t.setDaemon(true);
        return t;
    });

    static void runAll(Runnable[] jobs) {
        if (jobs.length == 1) { jobs[0].run(); return; }
        java.util.List<java.util.concurrent.Future<?>> fs = new ArrayList<>();
        for (int i = 1; i < jobs.length; i++) fs.add(POOL.submit(jobs[i]));
        jobs[0].run();
        for (java.util.concurrent.Future<?> f : fs) {
            try { f.get(); } catch (Exception e) { throw new RuntimeException(e); }
        }
    }

    private boolean[] done2;

    private void nccRow(int hy, List<float[]> useH, double[] tmax, int n, int step, int x0s, int x1s) {
        int y0 = hy - HTH / 2;
        if (y0 < 0 || y0 + HTH > H2) return;
        for (int hx = HTW / 2; hx + HTW - HTW / 2 <= W2; hx += step) nccAt(hx, hy, y0, useH, tmax, n);
    }

    private void nccRowMarked(int hy, List<float[]> useH, double[] tmax, int n) {
        int y0 = hy - HTH / 2;
        if (y0 < 0 || y0 + HTH > H2) return;
        for (int hx = HTW / 2; hx + HTW - HTW / 2 <= W2; hx++) {
            if (!done2[hy * W2 + hx]) continue;
            if ((hy - (ya / 2)) % 2 == 0 && (hx - HTW / 2) % 2 == 0) continue;   // 이미 계산한 자리
            nccAt(hx, hy, y0, useH, tmax, n);
        }
    }

    private void nccAt(int hx, int hy, int y0, List<float[]> useH, double[] tmax, int n) {
        final int W1 = W2 + 1;
        int x0 = hx - HTW / 2;
        double s1 = i1[(y0 + HTH) * W1 + x0 + HTW] - i1[y0 * W1 + x0 + HTW] - i1[(y0 + HTH) * W1 + x0] + i1[y0 * W1 + x0];
        double s2 = i2[(y0 + HTH) * W1 + x0 + HTW] - i2[y0 * W1 + x0 + HTW] - i2[(y0 + HTH) * W1 + x0] + i2[y0 * W1 + x0];
        double var = s2 - s1 * s1 / n;
        if (var < 1e-3) { r2[hy * W2 + hx] = 0f; return; }    // 무늬 없는 곳(하늘 등) = 0 (PC/OpenCV 와 같음, -1 은 '화면 밖')
        double den = Math.sqrt(var);
        float best = -1f;
        for (int k = 0; k < useH.size(); k++) {
            float[] t = useH.get(k);
            float acc = 0;
            for (int ty = 0; ty < HTH; ty++) {
                int go = (y0 + ty) * W2 + x0, to = ty * HTW;
                for (int tx = 0; tx < HTW; tx++) acc += t[to + tx] * g2[go + tx];
            }
            float vv = (float) (acc / den);
            if (vv > best) best = vv;
            if (vv > tmax[k]) tmax[k] = vv;
        }
        r2[hy * W2 + hx] = best;
    }

    /** 원래 크기 정규화 상관 (중심 x,y) */
    private double[] f1, f2;      // 원래 크기 적분 영상 (정밀 계산 창 합용)
    private int fStamp = -1;

    private void fullIntegral() {
        if (fStamp == nowI) return;
        fStamp = nowI;
        int W1 = W + 1;
        if (f1 == null || f1.length != W1 * (H + 1)) { f1 = new double[W1 * (H + 1)]; f2 = new double[W1 * (H + 1)]; }
        for (int y = 0; y < H; y++) {
            double s1 = 0, s2 = 0;
            for (int x = 0; x < W; x++) {
                double v = g[y * W + x];
                s1 += v; s2 += v * v;
                f1[(y + 1) * W1 + x + 1] = f1[y * W1 + x + 1] + s1;
                f2[(y + 1) * W1 + x + 1] = f2[y * W1 + x + 1] + s2;
            }
        }
    }

    double fullNcc(int cx, int cy, List<float[]> ts) {
        int x0 = cx - TW / 2, y0 = cy - TH / 2;
        if (x0 < 0 || y0 < 0 || x0 + TW > W || y0 + TH > H) return -2;
        fullIntegral();
        int W1 = W + 1;
        double s1 = f1[(y0 + TH) * W1 + x0 + TW] - f1[y0 * W1 + x0 + TW] - f1[(y0 + TH) * W1 + x0] + f1[y0 * W1 + x0];
        double s2 = f2[(y0 + TH) * W1 + x0 + TW] - f2[y0 * W1 + x0 + TW] - f2[(y0 + TH) * W1 + x0] + f2[y0 * W1 + x0];
        int n = TH * TW;
        double var = s2 - s1 * s1 / n;
        if (var < 1e-3) return 0;
        double den = Math.sqrt(var), best = -1;
        for (float[] t : ts) {
            float acc = 0;
            for (int ty = 0; ty < TH; ty++) {
                int go = (y0 + ty) * W + x0, to = ty * TW;
                for (int tx = 0; tx < TW; tx++) acc += t[to + tx] * g[go + tx];
            }
            best = Math.max(best, acc / den);
        }
        return best;
    }

    public double score(double x, double y) { return score(x, y, 4); }

    public double score(double x, double y, int tol) {
        int xi = (int) Math.round(x), yi = (int) Math.round(y);
        if (xi < 0 || xi >= W || yi < 0 || yi >= H) return -1.0;
        double best = -1e9;
        for (int yy = Math.max(0, yi - tol); yy <= Math.min(H - 1, yi + tol); yy++)
            for (int xx = Math.max(0, xi - tol); xx <= Math.min(W - 1, xi + tol); xx++)
                best = Math.max(best, r[yy * W + xx]);
        return best == -1e9 ? -1.0 : best;
    }

    /** 가장 가까운 계단 {거리, x, y} 또는 null */
    public double[] near(double x, double y, double tol) {
        double[] best = null;
        for (double[] b : blocks) {
            double d = Math.abs(b[0] - x) + Math.abs(b[1] - y);
            if (d <= tol && (best == null || d < best[0])) best = new double[]{d, b[0], b[1]};
        }
        return best;
    }

    public float[] crop(double x, double y) {
        int x0 = (int) Math.round(x - TW / 2.0), y0 = (int) Math.round(y - TH / 2.0);
        if (x0 < 0 || y0 < 0 || x0 + TW > W || y0 + TH > H) return null;
        float[] p = new float[TH * TW];
        for (int ty = 0; ty < TH; ty++) System.arraycopy(g, (y0 + ty) * W + x0, p, ty * TW, TW);
        return p;
    }

    static double std(float[] p) {
        double m = 0, s = 0;
        for (float v : p) m += v;
        m /= p.length;
        for (float v : p) s += (v - m) * (v - m);
        return Math.sqrt(s / p.length);
    }

    static double ncc(float[] a, float[] b) {
        if (a == null || b == null) return -1.0;
        double ma = 0, mb = 0;
        for (int i = 0; i < a.length; i++) { ma += a[i]; mb += b[i]; }
        ma /= a.length; mb /= b.length;
        double sab = 0, saa = 0, sbb = 0;
        for (int i = 0; i < a.length; i++) {
            double x = a[i] - ma, y = b[i] - mb;
            sab += x * y; saa += x * x; sbb += y * y;
        }
        double d = Math.sqrt(saa * sbb);
        return d > 1e-6 ? sab / d : -1.0;
    }

    /** (x,y) 칸 모양을 새로 등록 (이미 아는 모양이면 무시) */
    public boolean addShape(double x, double y) {
        float[] p = crop(x, y);
        if (p == null || std(p) < 10) return false;
        for (float[] t : bank) if (ncc(p, t) > 0.75 || maxShiftNcc(p, t) > 0.75) return false;
        bank.add(p);
        bankH.add(half(p));
        bankF.add(norm(p.clone()));
        while (used.size() < bank.size() - 1) used.add(0);
        used.add(nowI);
        if (bank.size() > 6) { bank.remove(1); bankH.remove(1); bankF.remove(1); used.remove(1); }
        return true;
    }

    public void popShape(int idx) {
        int i = idx < 0 ? bank.size() + idx : idx;
        if (i <= 0 || i >= bank.size()) return;
        bank.remove(i); bankH.remove(i); bankF.remove(i); used.remove(i);
    }

    /** PC 는 같은 크기 모양끼리 matchTemplate → 한 값. 그대로 ncc 로 충분 */
    private static double maxShiftNcc(float[] a, float[] b) { return ncc(a, b); }

    /** 화면 전체에서 마지막 모양과 비교한 값 (모양 배우기용, 절반 크기 근사) */
    public double scoreWith(float[] t, double cx, double cy, int tol) {
        List<float[]> one = new ArrayList<>();
        one.add(norm(t.clone()));
        double best = -1;
        for (int y = (int) cy - tol; y <= cy + tol; y++)
            for (int x = (int) cx - tol; x <= cx + tol; x++) best = Math.max(best, fullNcc(x, y, one));
        return best;
    }

    // ── 카메라 이동량 (위상 상관 + 칸끼리 맞추기 + 기준 프레임)
    private double[] prevReg = null, win = null;
    private int regW, regH;
    public static boolean DBGS = System.getenv("DBGS") != null;
    public static boolean MASK_CHAR = System.getenv("MASK") != null;
    public static boolean PC_MEAN = System.getenv("PCMEAN") != null;
    public static boolean MOT2D = System.getenv("NO2D") == null;
    public static boolean PRED = System.getenv("PRED") != null;
    public boolean havePred = false;
    public double predX = 0, predY = 0;
    public static int MAXPAIR = 16;
    static List<double[]> topK(List<double[]> l, int k) {
        if (l.size() <= k) return l;
        List<double[]> c = new ArrayList<>(l);
        c.sort((x, y) -> Double.compare(y[2], x[2]));
        return c.subList(0, k);
    }
    public static int DS = 8;   // 8: 위상상관 1/8 크기 (v1.10 과 같음), 0: 밝기 줄무늬 비교(v1.11 시험, 폰에서 더 나빴음)
    public static int DS_OLD = 8;                       // 카메라 위상상관 축소 배율 (8 또는 4)
    private int PR = 128, PC = 64;
    private Fft fr = new Fft(128), fc = new Fft(64);
    private double[] reg0, bufA, bufB, bufC, bufD, bufE, bufF;   // 1/4 크기로 계산 (대략값만 쓰고 칸끼리 맞추기로 정확히 바로잡음)
    private double[] pre, pim;      // 직전 프레임 스펙트럼
    private List<double[]> pblocks = null, kblocks = null;
    private double[] pshift = {0, 0};
    private double kaccX, kaccY, koutX, koutY;
    public boolean resetFlow = false;

    public void clearPrev() { prevReg = null; pre = null; pblocks = null; gPrev = null; }
    public static boolean ALIAS_SAD = System.getenv("SAD") != null;
    public static double SAD_RATIO = System.getenv("SADR") != null ? Double.parseDouble(System.getenv("SADR")) : 0.85;
    public int aliasSad = 0;
    private float[] gPrev = null;
    /** 직전 화면을 (dx,dy) 만큼 민 것과 지금 화면의 평균 밝기 차 (캐릭터 자리는 뺌) */
    private double sad(double dx, double dy) {
        int idx = (int) Math.round(dx), idy = (int) Math.round(dy);
        int y0 = (int) (0.12 * H), y1 = (int) (0.76 * H);
        double cx = FX * W, cyT = FY * H - 170, cyB = FY * H + 35;
        double s = 0; int n = 0;
        for (int y = y0; y < y1; y += 3) {
            int yp = y - idy;
            if (yp < 0 || yp >= H) continue;
            boolean rowChar = y > cyT && y < cyB;
            for (int x = 2; x < W; x += 3) {
                int xp = x - idx;
                if (xp < 0 || xp >= W) continue;
                if (rowChar && Math.abs(x - cx) < 75) continue;
                s += Math.abs(g[y * W + x] - gPrev[yp * W + xp]); n++;
            }
        }
        return n > 500 ? s / n : 1e9;
    }
    public void resetKey() { kblocks = null; }

    private double[] pv, ph, pvPrev, phPrev;

    /** 세로 줄무늬(행 평균)와 가로 줄무늬(열 평균)를 직전 화면과 맞춰 이동량 {dx, dy} (못 믿으면 null) */
    private double[] profileShift(int a, int b) {
        int rows = b - a;
        if (pv == null || pv.length != rows) { pv = new double[rows]; ph = new double[W]; pvPrev = null; phPrev = null; }
        double[] v1 = new double[rows], h1 = new double[W];
        for (int y = 0; y < rows; y++) {
            double s = 0; int o = (a + y) * W;
            for (int x = 0; x < W; x++) { double q = g[o + x]; s += q; h1[x] += q; }
            v1[y] = s / W;
        }
        for (int x = 0; x < W; x++) h1[x] /= rows;
        double[] res = null;
        if (pvPrev != null) {
            double[] by = bestLag(pvPrev, v1, -2, 70);
            double[] bx = bestLag(phPrev, h1, -130, 130);
            if (by != null && bx != null && by[1] > 0.85 && bx[1] > 0.85) {
                double dyp = by[0], dxp = bx[0];
                if (dyp > -1 && dyp < 70 && Math.abs(Math.abs(dxp) - dyp * DX / DY) < 2 + 0.3 * dyp) res = new double[]{dxp, dyp};
            }
        }
        pvPrev = v1; phPrev = h1;
        return res;
    }

    /** cur[i + lag] 이 prev[i] 와 가장 닮은 lag (소수점까지) 와 그때 상관값 */
    private static double[] bestLag(double[] prev, double[] cur, int lo, int hi) {
        int n = prev.length;
        double[] c = new double[hi - lo + 1];
        int bi = -1; double bv = -2;
        for (int L = lo; L <= hi; L++) {
            int i0 = Math.max(0, -L), i1 = Math.min(n, n - L);
            if (i1 - i0 < n / 2) { c[L - lo] = -2; continue; }
            double ma = 0, mb = 0; int m = i1 - i0;
            for (int i = i0; i < i1; i++) { ma += prev[i]; mb += cur[i + L]; }
            ma /= m; mb /= m;
            double sab = 0, saa = 0, sbb = 0;
            for (int i = i0; i < i1; i++) { double p = prev[i] - ma, q = cur[i + L] - mb; sab += p * q; saa += p * p; sbb += q * q; }
            double r = (saa > 1e-9 && sbb > 1e-9) ? sab / Math.sqrt(saa * sbb) : -2;
            c[L - lo] = r;
            if (r > bv) { bv = r; bi = L - lo; }
        }
        if (bi < 0) return null;
        double off = 0;
        if (bi > 0 && bi < c.length - 1 && c[bi - 1] > -2 && c[bi + 1] > -2) {
            double d = c[bi - 1] - 2 * c[bi] + c[bi + 1];
            if (d < 0) off = 0.5 * (c[bi - 1] - c[bi + 1]) / d;
        }
        return new double[]{bi + lo + off, bv};
    }

    private double[] shift() {
        if (resetFlow) { clearPrev(); resetFlow = false; }
        int a = (int) (0.10 * H), b = (int) (0.78 * H);
        double sx = 0, sy = 0;
        boolean have = false;
        if (DS == 0) {
            // 카메라 이동 어림값: 화면 세로·가로 밝기 줄무늬를 직전 화면과 비교 (원래 크기, 가벼움)
            double[] sh = profileShift(a, b);
            if (sh != null) { sx = sh[0]; sy = sh[1]; have = true; }
        } else {
            int rw = W / DS, rh = (b - a) / DS;
            int npr = DS == 8 ? 128 : 256, npc = DS == 8 ? 64 : 128;
            if (npr != PR) { PR = npr; PC = npc; fr = new Fft(PR); fc = new Fft(PC); bufA = null; pre = null; win = null; }
            if (reg0 == null || reg0.length != rw * rh) reg0 = new double[rw * rh];
            double[] reg = reg0;
            for (int y = 0; y < rh; y++)
                for (int x = 0; x < rw; x++) {
                    double sm = 0;
                    for (int yy = 0; yy < DS; yy++) {
                        int o = (a + DS * y + yy) * W + DS * x;
                        for (int xx = 0; xx < DS; xx++) sm += g[o + xx];
                    }
                    reg[y * rw + x] = sm / (DS * DS);
                }
            if (win == null || regW != rw || regH != rh) {
                regW = rw; regH = rh;
                win = new double[rw * rh];
                for (int y = 0; y < rh; y++)
                    for (int x = 0; x < rw; x++)
                        win[y * rw + x] = (0.5 - 0.5 * Math.cos(2 * Math.PI * x / (rw - 1))) * (0.5 - 0.5 * Math.cos(2 * Math.PI * y / (rh - 1)));
                if (MASK_CHAR) {
                    // 캐릭터 자리(화면 가운데 아래)는 카메라와 따로 움직이므로 빼고 비교
                    double cx = FX * W, cyTop = FY * H - 170, cyBot = FY * H + 35, hw = 75, edge = 24;
                    for (int y = 0; y < rh; y++)
                        for (int x = 0; x < rw; x++) {
                            double X = DS * x + DS / 2.0, Y = a + DS * y + DS / 2.0;
                            double ox = Math.max(0, Math.abs(X - cx) - hw), oy = Math.max(0, Math.max(cyTop - Y, Y - cyBot));
                            double d = Math.max(ox, oy);
                            double m = d >= edge ? 1 : 0.5 - 0.5 * Math.cos(Math.PI * d / edge);
                            win[y * rw + x] *= m;
                        }
                }
                pre = null;
            }
            if (bufA == null) { bufA = new double[PR * PC]; bufB = new double[PR * PC]; bufC = new double[PR * PC]; bufD = new double[PR * PC]; bufE = new double[PR * PC]; bufF = new double[PR * PC]; }
            double[] re = pre == bufA ? bufC : bufA, im = pre == bufA ? bufD : bufB;
            if (pre == null) { re = bufA; im = bufB; }
            java.util.Arrays.fill(re, 0); java.util.Arrays.fill(im, 0);
            double mw = 0, sw0 = 0;
            if (PC_MEAN) { for (int i = 0; i < rw * rh; i++) { mw += reg[i] * win[i]; sw0 += win[i]; } mw = sw0 > 0 ? mw / sw0 : 0; }
            for (int y = 0; y < rh && y < PR; y++)
                for (int x = 0; x < rw && x < PC; x++) re[y * PC + x] = (reg[y * rw + x] - mw) * win[y * rw + x];
            Fft.fft2(re, im, PR, PC, fr, fc, false);
            if (pre != null) {
                double[] cr = bufE, ci = bufF;
                java.util.Arrays.fill(cr, 0); java.util.Arrays.fill(ci, 0);
                for (int i = 0; i < PR * PC; i++) {
                    // P = F1 * conj(F2),  F1 = 직전, F2 = 지금
                    double xr = pre[i] * re[i] + pim[i] * im[i];
                    double xi = pim[i] * re[i] - pre[i] * im[i];
                    double m = Math.sqrt(xr * xr + xi * xi);
                    if (m > 1e-12) { cr[i] = xr / m; ci[i] = xi / m; }
                }
                Fft.fft2(cr, ci, PR, PC, fr, fc, true);
                // fftshift 후 최댓값
                int by = 0, bx = 0; double bv = -1e18;
                for (int i = 0; i < PR * PC; i++) if (cr[i] > bv) { bv = cr[i]; by = i / PC; bx = i % PC; }
                double sw = 0, wx = 0, wy = 0;
                for (int dy = -2; dy <= 2; dy++)
                    for (int dx = -2; dx <= 2; dx++) {
                        int yy = ((by + dy) % PR + PR) % PR, xx = ((bx + dx) % PC + PC) % PC;
                        double v = cr[yy * PC + xx];
                        sw += v; wx += v * (bx + dx); wy += v * (by + dy);
                    }
                double resp = sw / (PR * PC);
                double tx = sw != 0 ? wx / sw : bx, ty = sw != 0 ? wy / sw : by;
                // 감싸기: 절반 넘으면 음수 이동
                if (tx > PC / 2.0) tx -= PC;
                if (ty > PR / 2.0) ty -= PR;
                // OpenCV phaseCorrelate(prev, cur) 부호: 지금 프레임이 (dx,dy) 만큼 밀림
                double dxp = -tx * DS, dyp = -ty * DS;
                if (DBGS) System.err.printf(java.util.Locale.US, "PC resp=%.3f raw=(%.1f,%.1f)%n", resp, dxp, dyp);
                if (resp > 0.1 && dyp > -1 && dyp < 70 && (MOT2D ? Math.abs(dxp) < 110 : Math.abs(Math.abs(dxp) - dyp * DX / DY) < 2 + 0.3 * dyp)) {
                    sx = dxp; sy = dyp; have = true;
                }
            }
            pre = re; pim = im;
        }
        prevReg = null;
        double pcx = sx, pcy = sy;
        // 칸끼리 맞추기
        if (pblocks != null && !pblocks.isEmpty() && blocks.size() >= 2) {
            double priorX, priorY;
            if (have) { priorX = sx; priorY = sy; }
            else { priorX = pshift[0] * 0.7; priorY = pshift[1] * 0.7; }
            // 카메라는 캐릭터를 따라감 → 캐릭터가 화면 기준점에서 떨어진 만큼 다음 화면이 움직임 (예측)
            // 위상상관이 배경(느리게 움직임)에 끌려 예측과 크게 다르면 예측을 기준으로 씀
            if (PRED && havePred && (!have || Math.abs(sx - predX) + Math.abs(sy - predY) > 30)) { priorX = predX; priorY = predY; }
            double bestKey = 1e18; double bsx = 0, bsy = 0; boolean found = false;
            int top = 0;
            List<double[]> res = new ArrayList<>();
            if (MOT2D) {
                // 화면 이동은 대각선만이 아님 (카메라가 가로·세로 따로 따라감) → 계단 짝마다 이동 후보를 만들어 셈
                java.util.HashSet<Long> seen = new java.util.HashSet<>();
                // 계단이 아주 많을 때(금색 구간·동전) 계산이 폭증하지 않게 점수 높은 것만 짝 후보로
                List<double[]> pc0 = topK(pblocks, MAXPAIR), qc0 = topK(blocks, MAXPAIR);
                for (double[] p0 : pc0) for (double[] q0 : qc0) {
                    double cx0 = q0[0] - p0[0], cy0 = q0[1] - p0[1];
                    if (cy0 < -2 || cy0 > 48 || Math.abs(cx0) > 100) continue;
                    long key0 = ((long) Math.round(cx0) + 1000) * 10000 + Math.round(cy0) + 1000;
                    if (!seen.add(key0)) continue;
                    int nh = 0; double ex = 0, ey = 0, err = 0;
                    for (double[] p : pblocks) {
                        double m = 1e9, rx = 0, ry = 0;
                        for (double[] q : blocks) { double d = Math.abs(p[0] + cx0 - q[0]) + Math.abs(p[1] + cy0 - q[1]); if (d < m) { m = d; rx = q[0] - p[0] - cx0; ry = q[1] - p[1] - cy0; } }
                        if (m < 6) { nh++; err += m; ex += rx; ey += ry; }
                    }
                    if (nh >= 2) { res.add(new double[]{nh, err / nh, cx0 + ex / nh, cy0 + ey / nh}); top = Math.max(top, nh); }
                }
            }
            else for (int sg = 1; sg >= -1; sg -= 2) {
                for (int ti = 0; ti < 92; ti++) {
                    double t = ti * 0.5, ssx = sg * t * DX / DY;
                    int nh = 0; double err = 0;
                    for (double[] p : pblocks) {
                        double m = 1e9;
                        for (double[] q : blocks) m = Math.min(m, Math.abs(p[0] + ssx - q[0]) + Math.abs(p[1] + t - q[1]));
                        if (m < 6) { nh++; err += m; }
                    }
                    if (nh >= 2) { res.add(new double[]{nh, err / nh, ssx, t}); top = Math.max(top, nh); }
                }
            }
            if (!res.isEmpty()) {
                for (double[] c : res) {
                    if (c[0] < top - 1 || c[0] < 2) continue;
                    double key = Math.abs(c[3] - priorY) + (MOT2D ? 0.5 * Math.abs(c[2] - priorX) : 0) + 0.5 * c[1] + (c[0] == top ? 0 : 3);
                    if (key < bestKey) { bestKey = key; bsx = c[2]; bsy = c[3]; found = true; }
                }
                if (found) { sx = bsx; sy = bsy; }
            }
        }
        // 한 칸 착각 막기: 직선 구간은 계단만으로는 '한 칸 더/덜' 움직인 것과 구분이 안 됨
        // → 직전 화면 전체(배경·동전·꺾인 곳)와 직접 비교해 더 잘 맞는 쪽을 고름
        if (ALIAS_SAD && gPrev != null && gPrev.length == g.length) {
            double base = sad(sx, sy);
            double bx2 = sx, by2 = sy, bv2 = base;
            for (int k = -1; k <= 1; k += 2) for (int sg2 = -1; sg2 <= 1; sg2 += 2) {
                double ty = sy + k * DY;
                if (ty < -0.5 || ty > 46) continue;
                double tx0 = sx + (sg2 > 0 ? k * DX : -k * DX);
                for (double ex = -1.5; ex <= 1.51; ex += 1.5) for (double ey = -1; ey <= 1.01; ey += 1) {
                    double v = sad(tx0 + ex, ty + ey);
                    if (v < bv2) { bv2 = v; bx2 = tx0 + ex; by2 = ty + ey; }
                }
            }
            if (bv2 < SAD_RATIO * base) {
                if (DBGS) System.err.printf(java.util.Locale.US, "ALIAS (%.1f,%.1f)->(%.1f,%.1f) sad %.1f->%.1f%n", sx, sy, bx2, by2, base, bv2);
                sx = bx2; sy = by2; aliasSad++;
            }
        }
        if (gPrev == null || gPrev.length != g.length) gPrev = new float[g.length];
        System.arraycopy(g, 0, gPrev, 0, g.length);
        if (DBGS) { StringBuilder sb = new StringBuilder("BLK"); for (double[] bb : blocks) sb.append(String.format(java.util.Locale.US, " (%.0f,%.0f,%.2f)", bb[0], bb[1], bb[2])); System.err.println(sb); }
        if (DBGS) System.err.printf(java.util.Locale.US, "SHIFT have=%b pc=(%.1f,%.1f) bm=(%.1f,%.1f) nb=%d pb=%d%n", have, have ? pcx : 0, have ? pcy : 0, sx, sy, blocks.size(), pblocks == null ? 0 : pblocks.size());
        pshift = new double[]{sx, sy};
        pblocks = new ArrayList<>(blocks);
        // 기준 프레임과 직접 비교 (작은 오차가 쌓이지 않게)
        if (kblocks == null || kblocks.size() < 3) {
            kblocks = new ArrayList<>(blocks); kaccX = kaccY = koutX = koutY = 0;
            shiftX = sx; shiftY = sy;
            return new double[]{sx, sy};
        }
        double accX = kaccX + sx, accY = kaccY + sy;
        double[] best = null; double[] bestK = null;
        if (blocks.size() >= 3) {
            if (MOT2D) {
                // 1px 간격으로 찾고, 찾은 곳 주변만 0.5px 로 다듬기 (계산량 약 1/3)
                for (int pass = 0; pass < 2; pass++) {
                  double gx0, gy0, gr, gs;
                  if (pass == 0) { gx0 = accX; gy0 = accY; gr = 6; gs = 1.0; }
                  else { if (best == null) break; gx0 = best[0]; gy0 = best[1]; gr = 0.5; gs = 0.5; }
                  for (double t = gy0 - gr; t <= gy0 + gr + 0.01; t += gs)
                    for (double ssx = gx0 - gr; ssx <= gx0 + gr + 0.01; ssx += gs) {
                        int nh = 0; double err = 0;
                        for (double[] p : kblocks) {
                            double m = 1e9;
                            for (double[] q : blocks) m = Math.min(m, Math.abs(p[0] + ssx - q[0]) + Math.abs(p[1] + t - q[1]));
                            if (m < 4) { nh++; err += m; }
                        }
                        if (nh >= 3) {
                            double[] key = {-nh, err / nh + 0.02 * (Math.abs(t - accY) + Math.abs(ssx - accX))};
                            if (bestK == null || key[0] < bestK[0] || (key[0] == bestK[0] && key[1] < bestK[1])) {
                                bestK = key; best = new double[]{ssx, t, nh};
                            }
                        }
                    }
                }
            }
            int[] sgs = MOT2D ? new int[0] : Math.abs(accX) < 3 ? new int[]{1, -1} : new int[]{accX > 0 ? 1 : -1};
            for (int sg : sgs) {
                for (double t = Math.max(0.0, accY - 6); t <= accY + 6.01; t += 0.25) {
                    double ssx = sg * t * DX / DY;
                    int nh = 0; double err = 0;
                    for (double[] p : kblocks) {
                        double m = 1e9;
                        for (double[] q : blocks) m = Math.min(m, Math.abs(p[0] + ssx - q[0]) + Math.abs(p[1] + t - q[1]));
                        if (m < 4) { nh++; err += m; }
                    }
                    if (nh >= 3) {
                        double[] key = {-nh, err / nh + 0.02 * Math.abs(t - accY)};
                        if (bestK == null || key[0] < bestK[0] || (key[0] == bestK[0] && key[1] < bestK[1])) {
                            bestK = key; best = new double[]{ssx, t, nh};
                        }
                    }
                }
            }
        }
        int nkeep;
        if (best != null) {
            double incX = best[0] - koutX, incY = best[1] - koutY;
            kaccX = koutX = best[0]; kaccY = koutY = best[1];
            sx = incX; sy = incY;
            nkeep = (int) best[2];
        } else {
            kaccX = koutX = accX; kaccY = koutY = accY;
            nkeep = 0;
        }
        if (nkeep < Math.max(3, 0.5 * kblocks.size())) {
            kblocks = new ArrayList<>(blocks); kaccX = kaccY = koutX = koutY = 0;
        }
        pshift = new double[]{sx, sy};
        shiftX = sx; shiftY = sy;
        if (DBGS) System.err.printf(java.util.Locale.US, "OUT (%.1f,%.1f) nkeep=%d kb=%d%n", sx, sy, nkeep, kblocks.size());
        return new double[]{sx, sy};
    }
}
