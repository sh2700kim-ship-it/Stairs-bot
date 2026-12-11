package com.stairsbot.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 화면 위 점수 숫자 읽기 (픽셀 글꼴 3x5). 솔로: 가운데 위 / 대결: 왼쪽 위(내 점수). PC score_ocr.py 와 같음 */
public final class ScoreOcr {
    private ScoreOcr() {}
    // 매번 새로 만들지 않고 다시 씀 (폰에서 메모리 청소로 느려지지 않게). 한 스레드에서만 부름
    private static int[] LAB = new int[0], STACK = new int[0];
    private static boolean[] CREAM = new boolean[0];

    private static final String[] GL = {"####.##.##.####", "##..#..#..#.###", "###..#####..###", "###..####..####",
            "#.##.##.####..#", "####..###..####", "####..####.####", "####.#..#..#..#",
            "####.#####.####", "####.####..#..#"};

    /** 맨 앞 숫자를 못 읽었을 때 뒤쪽 숫자들 (값, 자리수). 다섯 자리 점수에서 맨 앞 '1' 을 놓치는 경우 대비 (v1.22) */
    public static int lastTail = -1, lastTailN = 0;

    /** 확실히 읽었으면 점수, 아니면 -1 */
    public static int read(int[] px, int W, int H) {
        lastTail = -1; lastTailN = 0;
        try {
            int[] v = read1(px, W, H, 115, 195, 27, 37, true);
            if (v == null) v = read1(px, W, H, 170, 235, 16, 28, false);
            if (v == null || v[1] != 0) return -1;
            return v[0];
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static int[] read1(int[] px, int W, int H, int y0, int y1, int hmin, int hmax, boolean center) {
        double sy = H / 780.0, sx = W / 360.0;
        int a = (int) (y0 * sy), b = (int) (y1 * sy);
        int bh = b - a;
        if (LAB.length < W * bh) { LAB = new int[W * bh]; CREAM = new boolean[W * bh]; STACK = new int[W * bh]; }
        int[] lab = LAB;
        boolean[] cream = CREAM;
        java.util.Arrays.fill(lab, 0, W * bh, 0);
        for (int y = 0; y < bh; y++)
            for (int x = 0; x < W; x++) {
                int c = px[(a + y) * W + x];
                int R = (c >> 16) & 255, G = (c >> 8) & 255, B = c & 255;
                cream[y * W + x] = R > 170 && G > 160 && B > 140 && (R - B) < 70;
            }
        // 8방향 연결 덩어리 (PC 와 같게)
        List<int[]> st = new ArrayList<>();     // x,y,w,h,area,label
        int[] stack = STACK;
        int nl = 0;
        for (int i = 0; i < W * bh; i++) {
            if (!cream[i] || lab[i] != 0) continue;
            nl++;
            int sp = 0; stack[sp++] = i; lab[i] = nl;
            int minx = W, miny = bh, maxx = -1, maxy = -1, ar = 0;
            while (sp > 0) {
                int p = stack[--sp];
                int x = p % W, y = p / W;
                ar++;
                if (x < minx) minx = x; if (x > maxx) maxx = x;
                if (y < miny) miny = y; if (y > maxy) maxy = y;
                for (int oy = -1; oy <= 1; oy++) {
                    int yy = y + oy;
                    if (yy < 0 || yy >= bh) continue;
                    for (int ox = -1; ox <= 1; ox++) {
                        int xx = x + ox;
                        if ((ox == 0 && oy == 0) || xx < 0 || xx >= W) continue;
                        int q = yy * W + xx;
                        if (cream[q] && lab[q] == 0) { lab[q] = nl; stack[sp++] = q; }
                    }
                }
            }
            st.add(new int[]{minx, miny, maxx - minx + 1, maxy - miny + 1, ar, nl});
        }
        List<int[]> bx = new ArrayList<>();
        for (int[] s : st) {
            int x = s[0], w = s[2], h = s[3], ar = s[4];
            double k = h / (32 * sy);
            if (hmin * sy <= h && h <= hmax * sy && 8 * sx * k <= w && w <= 27 * sx * k && ar > 0.35 * w * h)
                if (center || x + w < 0.48 * W) bx.add(s);
        }
        if (bx.isEmpty()) return null;
        double ys = median(bx, 1);
        List<int[]> f = new ArrayList<>();
        for (int[] s : bx) if (Math.abs(s[1] - ys) <= 3 * sy) f.add(s);
        bx = f;
        bx.sort((p, q) -> p[0] != q[0] ? Integer.compare(p[0], q[0]) : Integer.compare(p[1], q[1]));
        if (bx.isEmpty()) return null;
        double k = median(bx, 3) / (32 * sy);
        if (center) {
            double cx = 0;
            for (int[] s : bx) cx += s[0] + s[2] / 2.0;
            cx /= bx.size();
            if (Math.abs(cx - W / 2.0) > 40 * sx) return null;
        } else {
            List<int[]> keep = new ArrayList<>();
            keep.add(bx.get(0));
            for (int i = 1; i < bx.size(); i++) {
                int[] p = keep.get(keep.size() - 1), q = bx.get(i);
                double d = (q[0] + q[2]) - (p[0] + p[2]);
                if (26 * sx * k <= d && d <= 38 * sx * k) keep.add(q); else break;
            }
            bx = keep;
        }
        boolean tailOnly = false;
        for (int i = 1; i < bx.size(); i++) {
            int[] p = bx.get(i - 1), q = bx.get(i);
            double d = (q[0] + q[2]) - (p[0] + p[2]);
            if (!(26 * sx * k <= d && d <= 38 * sx * k)) {
                // 맨 앞 칸만 간격이 어긋나면(다섯 자리 맨 앞 '1') 그 칸을 빼고 뒤쪽만 읽음 → 칸수로 앞자리 복원
                if (i == 1 && bx.size() >= 4) { bx = new ArrayList<>(bx.subList(1, bx.size())); i = 0; tailOnly = true; continue; }
                return null;
            }
        }
        StringBuilder s = new StringBuilder();
        int worst = 0, worstTail = 0;
        double gw = 23 * sx * k;
        for (int[] q : bx) {
            int x = q[0], y = q[1], w = q[2], h = q[3], id = q[5];
            double x0 = x + w - gw;
            boolean[] bits = new boolean[15];
            int bi = 0;
            for (int rr = 0; rr < 5; rr++) {
                int yy = (int) (y + (rr + 0.5) * h / 5);
                for (int c = 0; c < 3; c++) {
                    int xx = (int) (x0 + (c + 0.5) * gw / 3);
                    boolean on = false;
                    if (xx >= x) {
                        // Python: m[yy-y-1:yy-y+2, max(0,xx-1):xx+2] (m 은 덩어리 세로 범위만)
                        int ya_ = Math.max(0, yy - y - 1), yb_ = Math.min(h, yy - y + 2);
                        int xa = Math.max(0, xx - 1), xb = Math.min(W, xx + 2);
                        int n = 0, on1 = 0;
                        for (int r2 = ya_; r2 < yb_; r2++)
                            for (int c2 = xa; c2 < xb; c2++) { n++; if (lab[(y + r2) * W + c2] == id) on1++; }
                        on = n > 0 && on1 * 2 > n;
                    }
                    bits[bi++] = on;
                }
            }
            int bestK = 0, bestD = 99;
            for (int d = 0; d < 10; d++) {
                int dd = 0;
                for (int i = 0; i < 15; i++) if ((GL[d].charAt(i) == '#') != bits[i]) dd++;
                if (dd < bestD) { bestD = dd; bestK = d; }
            }
            if (s.length() > 0) worstTail = Math.max(worstTail, bestD);
            s.append(bestK);
            worst = Math.max(worst, bestD);
        }
        if (tailOnly) {
            if (lastTail < 0 && worst == 0 && s.length() >= 3) { lastTail = Integer.parseInt(s.toString()); lastTailN = s.length(); }
            return null;
        }
        if (s.length() >= 3 && s.length() <= 7) {
            if (lastTail >= 0) { } else if (worst == 0) { lastTail = Integer.parseInt(s.toString()); lastTailN = s.length(); }
            else if (worstTail == 0 && s.length() >= 4) { lastTail = Integer.parseInt(s.substring(1)); lastTailN = s.length() - 1; }
        }
        if (s.length() == 0 || s.length() > 7) return null;
        return new int[]{Integer.parseInt(s.toString()), worst};
    }

    /** 읽은 점수가 지금 칸수와 안 맞으면(앞자리 놓침) 뒤쪽 자리만으로 칸수에 맞춰 복원. 못 하면 원래 값 */
    public static int fixWithSteps(int sc, int steps) {
        if (steps < 1000) return sc;
        if (sc >= 0 && steps - sc >= 0 && steps - sc <= 15) return sc;
        if (lastTail < 0 || lastTailN < 3 || lastTailN > 6) return sc;
        int m = 1;
        for (int i = 0; i < lastTailN; i++) m *= 10;
        int c = lastTail + m * (int) Math.round((steps - lastTail) / (double) m);
        return (steps - c >= 0 && steps - c <= 15) ? c : sc;
    }

    private static double median(List<int[]> l, int idx) {
        double[] v = new double[l.size()];
        for (int i = 0; i < v.length; i++) v[i] = l.get(i)[idx];
        Arrays.sort(v);
        int n = v.length;
        return n % 2 == 1 ? v[n / 2] : 0.5 * (v[n / 2 - 1] + v[n / 2]);
    }
}
