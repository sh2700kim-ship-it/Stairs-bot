package com.stairsbot.core;

import java.util.ArrayList;
import java.util.List;

/** 앞길 찾기 / 시작 칸 / 새 계단 색 (PC stair_track.py plan, start_cur, new_theme_step) */
public final class Plan {
    private Plan() {}
    static final double DX = StairsVision.DX, DY = StairsVision.DY;

    /** 앞으로 depth칸까지 가능한 길을 모두 보고 가장 잘 이어지는 쪽의 첫 방향을 n번 고름 (1=오른쪽, -1=왼쪽) */
    public static boolean CONT = System.getenv("NOCONT") == null;
    public static boolean EDGE = System.getenv("NOEDGE") == null;
    public static double EDGE_PX = 18;
    /** 계단 틀(가로 53px)이 화면 밖으로 잘리는 자리는 '모름'(-1) */
    public static boolean onScr(StairsVision V, double x, double y) {
        return x >= EDGE_PX && x <= V.W - EDGE_PX && y >= StairsVision.HTH + 2 && y <= V.H - StairsVision.HTH - 2;
    }
    static double sc(StairsVision V, double x, double y) {
        if (EDGE && !onScr(V, x, y)) return -1.0;
        return V.score(x, y);
    }
    static boolean inHide(double[] h, double x, double y) {
        return Math.abs(x - h[0]) < StairsVision.HIDE_DX && h[1] - StairsVision.HIDE_UP < y && y < h[1] + StairsVision.HIDE_DN;
    }

    public static List<Integer> plan(StairsVision V, double cx, double cy, int n, int depth, double evid,
                                     Double firstMin, double[] hide, Double strictOffs) {
        List<Integer> out = new ArrayList<>();
        int nseq = 1 << depth;
        for (int it = 0; it < n; it++) {
            double bestR = -9, bestL = -9;
            boolean offR = false, offL = false;
            for (int m = 0; m < nseq; m++) {
                // itertools.product((1,-1), repeat) 순서: 비트 0 = 1, 비트 1 = -1 (앞자리부터)
                double x = cx, y = cy, tot = 0, w = 1.0;
                int first = 0;
                for (int j = 0; j < depth; j++) {
                    int s = ((m >> (depth - 1 - j)) & 1) == 0 ? 1 : -1;
                    if (j == 0) first = s;
                    x += s * DX;
                    y -= DY;
                    double v = sc(V, x, y);
                    if (v < -0.5) {
                        if (j < 2) { if (first > 0) offR = true; else offL = true; }
                        v = 0.0;
                    }
                    tot += w * (v >= evid ? v : 0.0);
                    w *= 0.85;
                }
                if (first > 0) bestR = Math.max(bestR, tot); else bestL = Math.max(bestL, tot);
            }
            double a = bestR, b = bestL, hi = Math.max(a, b);
            if (hi < 0.8 || Math.abs(a - b) < 0.35) break;
            int s1 = a > b ? 1 : -1;
            boolean offOther = s1 > 0 ? offL : offR;
            if (offOther && sc(V, cx + s1 * DX, cy - DY) < 0.7) break;
            double vs = sc(V, cx + s1 * DX, cy - DY), vo = sc(V, cx - s1 * DX, cy - DY);
            if (vs < -0.5 || (vo < -0.5 && vs < (strictOffs == null ? 0.7 : strictOffs))) break;
            if (firstMin != null && vs < firstMin) {
                double nx = cx + s1 * DX, ny = cy - DY;
                if (!(hide != null && Math.abs(nx - hide[0]) < StairsVision.HIDE_DX
                        && hide[1] - StairsVision.HIDE_UP < ny && ny < hide[1] + StairsVision.HIDE_DN)) break;
            }
            // 다음 칸 뒤에 이어지는 칸이 화면 안인데 하나도 없으면 가짜(캐릭터 효과·동전 등)로 봄
            if (CONT) {
                double nx = cx + s1 * DX, ny = cy - DY;
                double c1x = nx + DX, c2x = nx - DX, c_y = ny - DY;
                boolean on1 = onScr(V, c1x, c_y), on2 = onScr(V, c2x, c_y);
                boolean hid = hide != null && (inHide(hide, c1x, c_y) || inHide(hide, c2x, c_y) || inHide(hide, nx, ny));
                if (on1 && on2 && !hid && Math.max(sc(V, c1x, c_y), sc(V, c2x, c_y)) < 0.45) break;
            }
            out.add(s1);
            cx += s1 * DX;
            cy -= DY;
        }
        return out;
    }

    /** 게임 시작(캐릭터가 땅에 섬): 캐릭터 옆 첫 칸을 찾아 '가상의 지금 칸' {x,y} */
    public static double[] startCur(StairsVision V) {
        int W = V.W, H = V.H;
        double sx = StairsVision.START_X * W, fy = StairsVision.FY * H;
        double[] best = null;
        for (int s = 1; s >= -1; s -= 2) {
            double x0 = s > 0 ? sx + 25 : sx - 100, x1 = s > 0 ? sx + 100 : sx - 25;
            int y0 = (int) (fy - 16), y1 = (int) (fy + 16);
            int xa = Math.max(0, (int) x0), xb = (int) x1;
            double v = -9; int bx = -1, by = -1;
            for (int y = y0; y < y1; y++)
                for (int x = xa; x < xb && x < W; x++) {
                    double r = V.r[y * W + x];
                    if (r > v) { v = r; bx = x; by = y; }
                }
            if (bx < 0) continue;
            double up = Math.max(V.score(bx + DX, by - DY), V.score(bx - DX, by - DY));
            double sc = v + 0.5 * up;
            if (v > 0.5 && up > 0.5 && (best == null || sc > best[0])) best = new double[]{sc, s, bx, by};
        }
        if (best == null) return null;
        return new double[]{best[2] - best[1] * DX, best[3] + DY};
    }

    /** 아는 모양으로 다음 칸이 안 보일 때: 위 칸과 서로 닮은 쪽. 반환 {방향, x, y} 또는 null */
    public static double[] newThemeStep(StairsVision V, double ex, double ey) {
        double[] res = new double[3];
        for (int s = 1; s >= -1; s -= 2) {
            double x1 = ex + s * DX, y1 = ey - DY;
            float[] c1 = V.crop(x1, y1);
            if (c1 == null || StairsVision.std(c1) < 12) { res[s + 1] = -1.0; continue; }
            double up = Math.max(StairsVision.ncc(c1, V.crop(x1 + DX, y1 - DY)), StairsVision.ncc(c1, V.crop(x1 - DX, y1 - DY)));
            double bad = -9;
            double[][] offs = {{DX, 0}, {-DX, 0}, {0, -DY}, {0, DY}};
            for (double[] o : offs) bad = Math.max(bad, StairsVision.ncc(c1, V.crop(x1 + o[0], y1 + o[1])));
            res[s + 1] = up - Math.max(bad, 0.0);
        }
        double a = res[2], b = res[0];
        int s = a > b ? 1 : -1;
        if (Math.max(a, b) >= 0.35 && Math.min(a, b) < 0.1) return new double[]{s, ex + s * DX, ey - DY};
        return null;
    }
}
