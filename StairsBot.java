package com.stairsbot.core;

import java.util.ArrayList;
import java.util.List;

/** 무한의 계단 자동 플레이 판단 (PC 봇 stairs_bot.py 솔로 최종판 / 대결판을 옮김).
 *  화면(px, RGB) 을 받아 누를 버튼을 Touch 로 보냄. 누르기는 바깥(서비스)에서 순서대로 실행 */
public final class StairsBot {
    public interface Touch {
        /** 화면 비율 좌표 (0~1) 의 버튼을 holdMs 동안 누르기 (줄에 넣기만) */
        void tap(double fx, double fy, int holdMs, boolean turn);
        /** 아직 안 누른(누르는 중 포함) 개수 */
        int qlen();
        /** 마지막으로 누르기가 끝난 시각 (초) */
        double lastExec();
    }

    public interface Log { void log(String s); }

    // 설정 (PC CFG)
    public static final double TURN_BX = 0.165, TURN_BY = 0.835, CLIMB_BX = 0.835, CLIMB_BY = 0.835;
    public static final int TAP_HOLD_MS = 40, TAP_GAP_MS = 35, TURN_GAP_MS = 70;
    public static int startFacing = -1;          // 게임 시작 때 바라보는 방향 (저장값)

    public final boolean versus;
    final int queueMax;
    final double evid, earlyStuck, lateStuck, lateBest, lateMargin, giveupStuck, giveupMargin;

    public final StairsVision V;
    public String kind = "";
    public String dbg = "";
    public int lostPx = 0;                // 위치를 크게(60px+) 다시 맞춘 순간 (바깥에서 장면 저장 후 0 으로)               // 판단 내부 값 (기록용)
    public int steps = 0;
    public int scoreNow = -1;
    public Integer ended = null;
    public Log log = s -> {};
    public boolean startFacingChanged = false;
    public double bonusUntil = -1;          // 보너스 화면인 동안 (바깥에서 설정)
    private boolean afterBonus = false;

    private final float[] gem = StairsData.gem(), gold = StairsData.gold();
    private final List<float[]> exGem = new ArrayList<>(), exGold = new ArrayList<>(), exBoth = new ArrayList<>(), exNone = new ArrayList<>();

    // 상태
    private Double outSince = null;
    private List<double[]> startSeen = new ArrayList<>();
    private Integer forceFirst = null;
    private final List<Integer> hist = new ArrayList<>();
    public int facing;
    private boolean started = false, firstConf = false;
    private double[] endW = null;
    private int syncSteps = -1, waitSync = -1;
    private int fineStill = 0;
    private double tLastTap = -9.0;
    private final double[] cam = {0, 0};
    public double camX() { return cam[0]; }
    public double camY() { return cam[1]; }
    private final List<double[]> wmap = new ArrayList<>();   // {wx, wy, t갱신, t처음}
    private double tPrevFrame = Double.NaN, lastNow = Double.NaN;
    private final double[] dts = new double[6];
    private int dtsN = 0;
    private float[] prevScoreImg = null;
    private int scoreStill = 0;

    public StairsBot(boolean versus) {
        this.versus = versus;
        V = new StairsVision(StairsData.block());
        exGem.add(gem); exGold.add(gold); exBoth.add(gem); exBoth.add(gold);
        // v1.22: 대결모드도 솔로(17927칸 신기록)와 같은 설정 사용
        queueMax = 8; evid = 0.7; earlyStuck = 0.25; lateStuck = 0.7; lateBest = 0.4; lateMargin = 0.15; giveupStuck = 1.4; giveupMargin = 0.05;
        reset();
    }

    public void reset() {
        startSeen = new ArrayList<>();
        forceFirst = null;
        hist.clear();
        facing = startFacing;
        steps = 0;
        started = false;
        firstConf = false;
        endW = null;
        syncSteps = -1;
        waitSync = -1;
        fineStill = 0;
        tLastTap = -9.0;
        cam[0] = cam[1] = 0;
        wmap.clear();
        runBuf.clear(); runPrevE = null; runTapX = runTapY = 0; lastRunFix = -9;
    }

    /** 보너스(동전 먹기) 화면: 아래 가운데 큰 분홍 BONUS 버튼 (분홍 테두리 + 노란 글자) */
    public static boolean isBonus(int[] px, int w, int h) {
        int y0 = (int) (0.80 * h), y1 = (int) (0.89 * h), x0 = (int) (0.12 * w), x1 = (int) (0.88 * w);
        int n = 0, pink = 0, yel = 0;
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                int c = px[y * w + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                n++;
                if (r > 220 && g < 160 && b > 170) pink++;
                if (r > 220 && g > 190 && b < 130) yel++;
            }
        return n > 0 && pink > 0.12 * n && yel > 0.10 * n;
    }

    /** 게임 오버 화면의 보너스 'B' 버튼이 활성(분홍 줄무늬 + 노란 B)이면 중심 {x, y} (픽셀), 아니면 null */
    public static double[] findBonusB(int[] px, int w, int h) {
        int y0 = (int) (0.55 * h), y1 = (int) (0.80 * h), x0 = (int) (0.35 * w), x1 = (int) (0.80 * w);
        java.util.List<int[]> pts = new java.util.ArrayList<>();
        for (int y = y0; y < y1; y++)
            for (int x = x0; x < x1; x++) {
                int c = px[y * w + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                if (r > 220 && g > 80 && g < 190 && b > 180) pts.add(new int[]{x, y});
            }
        if (pts.size() < 0.004 * h * w) return null;
        double[] xs = new double[pts.size()], ys = new double[pts.size()];
        for (int i = 0; i < xs.length; i++) { xs[i] = pts.get(i)[0]; ys[i] = pts.get(i)[1]; }
        double cx = pct(xs, 50), cy = pct(ys, 50);
        double[] dx = new double[xs.length], dy = new double[xs.length];
        for (int i = 0; i < xs.length; i++) { dx[i] = Math.abs(xs[i] - cx); dy[i] = Math.abs(ys[i] - cy); }
        if (pct(dx, 90) > 0.12 * w || pct(dy, 90) > 0.06 * h) return null;
        int by0 = (int) Math.max(0, cy - 0.04 * h), by1 = (int) Math.min(h, cy + 0.04 * h);
        int bx0 = (int) Math.max(0, cx - 0.1 * w), bx1 = (int) Math.min(w, cx + 0.1 * w);
        int n = 0, yel = 0;
        for (int y = by0; y < by1; y++)
            for (int x = bx0; x < bx1; x++) {
                int c = px[y * w + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                n++;
                if (r > 220 && g > 190 && b < 120) yel++;
            }
        if (n == 0 || yel < 0.02 * n) return null;
        return new double[]{cx, cy};
    }

    private static double pct(double[] v, double p) {
        double[] a = v.clone();
        java.util.Arrays.sort(a);
        double k = (a.length - 1) * p / 100.0;
        int f = (int) Math.floor(k), c = (int) Math.ceil(k);
        return f == c ? a[f] : a[f] + (a[c] - a[f]) * (k - f);
    }

    static boolean inGame(int[] px, int w, int h) {
        int ok = 0;
        double[][] xs = {{0.02, 0.20}, {0.80, 0.98}};
        for (double[] xr : xs) {
            int y0 = (int) (0.79 * h), y1 = (int) (0.88 * h), x0 = (int) (xr[0] * w), x1 = (int) (xr[1] * w);
            int n = 0, cream = 0, red = 0;
            for (int y = y0; y < y1; y++)
                for (int x = x0; x < x1; x++) {
                    int c = px[y * w + x];
                    int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                    n++;
                    if (r > 215 && g > 170 && b < 190 && r - b > 40) cream++;
                    if (r > 170 && g < 90 && b < 90) red++;
                }
            if (n > 0 && cream > 0.3 * n && red > 0.1 * n) ok++;
        }
        return ok >= 1;
    }

    private static double[] nearestTo(List<double[]> blocks, double fx, double fy) {
        double[] best = null;
        for (double[] b : blocks) {
            double d = Math.abs(b[0] - fx) + Math.abs(b[1] - fy);
            if (best == null || d < best[0]) best = new double[]{d, b[0], b[1]};
        }
        return best;
    }

    private void press(Touch t, int d) {
        boolean turn = d != facing;
        if (t != null) t.tap(turn ? TURN_BX : CLIMB_BX, turn ? TURN_BY : CLIMB_BY, TAP_HOLD_MS, turn);
        facing = d;
    }

    public void step(int[] px, int pw, int ph, double now, Touch touch) {
        V.work(px, pw, ph);
        int W = V.W, H = V.H;
        double dtf = Double.isNaN(tPrevFrame) ? 0 : now - tPrevFrame;
        tPrevFrame = now;
        dts[dtsN % 6] = dtf; dtsN++;
        // 폰은 화면을 PC 보다 드물게 받음 → '늦게 받음' 기준을 평소 간격에 맞춤
        double[] dd = dts.clone();
        java.util.Arrays.sort(dd, 0, Math.min(6, dtsN));
        double medDt = dtsN >= 6 ? dd[3] : 0.03;
        double gapThr = Math.max(0.1, 2.5 * medDt);
        if (dtf > gapThr && steps > 0) {
            if (waitSync != steps) waitSince = now;
            waitSync = steps;
            if (dtf > 2 * gapThr) log.log(String.format("화면을 %.2f초 늦게 받음 → 위치 다시 맞춘 뒤 계속", dtf));
        }
        if (!inGame(px, pw, ph) && now < bonusUntil) {
            kind = "보너스 게임 중";
            outSince = null;
            V.clearPrev();
            afterBonus = true;
            return;
        }
        if (!inGame(px, pw, ph)) {
            if (outSince == null) outSince = now;
            kind = "게임 화면 아님";
            if (steps > 0 && now - outSince > 1.0) {
                if (steps <= 2 && firstConf) {
                    startFacing = -startFacing;
                    startFacingChanged = true;
                    log.log("첫 칸에서 끝남 → 시작 방향을 " + (startFacing > 0 ? "오른쪽" : "왼쪽") + "으로 바꿈");
                }
                log.log("게임 끝 (" + steps + "칸)");
                ended = steps;
                reset();
            }
            V.clearPrev();
            return;
        }
        outSince = null;
        if (afterBonus) {
            afterBonus = false;
            if (started) {
                syncSteps = -1;
                waitSync = steps;
                wmap.clear();
                V.resetKey();
                log.log("보너스 끝 → 위치 다시 맞춘 뒤 계속");
            }
        }
        // 이벤트 계단(분홍 GEM / 금색 GOLD)
        int tot = 0, pink = 0, yel = 0;
        for (int y = 0; y < ph; y += 4)
            for (int x = 0; x < pw; x += 4) {
                int c = px[y * pw + x];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                tot++;
                if (r > 200 && g < 130 && b > 120) pink++;
                if (r > 200 && g > 140 && b < 90) yel++;
            }
        boolean pk = pink > 0.004 * tot, gd = yel > 0.02 * tot;
        V.setExtra(pk && gd ? exBoth : pk ? exGem : gd ? exGold : exNone);
        double[] sh = V.update();
        double dx = sh[0], dy = sh[1];
        cam[0] += dx;
        cam[1] += dy;
        // 카메라 오차 바로잡기: 또렷한 계단을 처음 본 자리(지도)와 맞춤
        List<double[]> res = new ArrayList<>();
        for (double[] b : V.blocks) {
            if (b[2] < 0.85) continue;
            double wx = b[0] - cam[0], wy = b[1] - cam[1];
            for (double[] e : wmap)
                if (Math.abs(e[0] - wx) + Math.abs(e[1] - wy) < 14 && now - e[3] > 0.15) { res.add(new double[]{wx - e[0], wy - e[1]}); break; }
        }
        if (res.size() >= 4) {
            double rx = median(res, 0), ry = median(res, 1);
            List<double[]> dev = new ArrayList<>();
            for (double[] q : res) dev.add(new double[]{Math.abs(q[0] - rx) + Math.abs(q[1] - ry)});
            double mad = median(dev, 0);
            if (mad < 4 && Math.abs(rx) + Math.abs(ry) > 0.5) { cam[0] += 0.5 * rx; cam[1] += 0.5 * ry; }
        }
        if (ALIAS_MAP) aliasFix(now);
        for (double[] b : V.blocks) {
            if (b[2] < 0.85) continue;
            double wx = b[0] - cam[0], wy = b[1] - cam[1];
            boolean hit = false;
            for (double[] e : wmap) if (Math.abs(e[0] - wx) + Math.abs(e[1] - wy) < 16) { e[2] = now; hit = true; break; }
            if (!hit) wmap.add(new double[]{wx, wy, now, now});
        }
        wmap.removeIf(e -> now - e[2] >= 6.0);
        double dt = Math.min(0.1, Math.max(0.008, Double.isNaN(lastNow) ? 0.033 : now - lastNow));
        lastNow = now;
        double spd = (Math.abs(dx) + Math.abs(dy)) / dt;
        fineStill = spd >= 20 ? 0 : fineStill + 1;
        int qlen = touch != null ? touch.qlen() : 0;
        double fx = StairsVision.FX * W, fy = StairsVision.FY * H;
        // 다음 화면의 카메라 이동 예측 (캐릭터가 기준점 F 에서 떨어진 만큼 따라감, 45ms 에 약 절반)
        if (endW != null && steps > 0) {
            int dn = (scoreNow >= 0 && steps - scoreNow >= 0 && steps - scoreNow <= hist.size()) ? scoreNow : Math.max(0, steps - qlen);
            int k2 = Math.max(0, Math.min(hist.size(), steps - dn));
            int hs2 = 0;
            for (int i = hist.size() - k2; i < hist.size(); i++) hs2 += hist.get(i);
            double chx = endW[0] + cam[0] - hs2 * StairsVision.DX, chy = endW[1] + cam[1] + k2 * StairsVision.DY;
            double a = 1 - Math.pow(0.5, dt / 0.045);
            V.predX = a * (fx - chx); V.predY = a * (fy - chy); V.havePred = true;
        } else V.havePred = false;
        // 점수 숫자 자리가 그대로인지
        int sy0 = (int) (0.176 * H), sy1 = (int) (0.232 * H), sx0 = (int) (0.33 * W), sx1 = (int) (0.65 * W);
        float[] sc = new float[(sy1 - sy0) * (sx1 - sx0)];
        for (int y = sy0, i = 0; y < sy1; y++) for (int x = sx0; x < sx1; x++) sc[i++] = V.g[y * W + x];
        if (prevScoreImg != null && prevScoreImg.length == sc.length) {
            double m = 0;
            for (int i = 0; i < sc.length; i++) m += Math.abs(sc[i] - prevScoreImg[i]);
            scoreStill = m / sc.length < 4.0 ? scoreStill + 1 : 0;
        } else scoreStill = 0;
        prevScoreImg = sc;

        // ── 출발
        if (!started) {
            double[] c = Plan.startCur(V);
            boolean mid = false;
            int sn = scoreNow;
            if (c == null && sn <= 0) {
                double sxs = StairsVision.START_X * W;
                List<double[]> good = new ArrayList<>(), bad = new ArrayList<>();
                for (int s_ = -1; s_ <= 1; s_ += 2) {
                    double bx_ = sxs + s_ * StairsVision.DX, by_ = fy;
                    double v_ = -9, up_ = -9;
                    for (int ox = -4; ox <= 4; ox += 2) for (int oy = -4; oy <= 4; oy += 2) v_ = Math.max(v_, V.score(bx_ + ox, by_ + oy));
                    for (int u = -1; u <= 1; u += 2) for (int ox = -4; ox <= 4; ox += 4) for (int oy = -4; oy <= 4; oy += 4)
                        up_ = Math.max(up_, V.score(bx_ + u * StairsVision.DX + ox, by_ - StairsVision.DY + oy));
                    if (v_ > 0.4 && up_ > 0.7) good.add(new double[]{s_});
                    if (up_ < 0.3) bad.add(new double[]{s_});
                }
                if (good.size() == 1 && bad.size() == 1) {
                    c = new double[]{sxs, fy + StairsVision.DY};
                    forceFirst = (int) good.get(0)[0];
                }
            }
            if (c == null && sn >= 1 && sn <= 9) {
                double[] cc = nearestTo(V.blocks, fx, fy);
                if (cc != null && cc[0] <= 6) { c = new double[]{cc[1], cc[2]}; mid = true; }
            }
            if (c == null) {
                if (!startSeen.isEmpty() && now - startSeen.get(startSeen.size() - 1)[0] > 0.8) startSeen = new ArrayList<>();
                kind = "시작 칸 찾는 중";
                return;
            }
            if (!startSeen.isEmpty()) {
                double[] l = startSeen.get(startSeen.size() - 1);
                if (Math.abs(l[1] - c[0]) + Math.abs(l[2] - c[1]) > 4) startSeen = new ArrayList<>();
            }
            startSeen.add(new double[]{now, c[0], c[1]});
            if (now - startSeen.get(0)[0] < 0.25) { kind = "시작 칸 확인 중"; return; }
            log.log("게임 시작 칸 찾음");
            started = true;
            firstConf = true;
            facing = startFacing;
            endW = new double[]{c[0] - cam[0], c[1] - cam[1]};
            if (mid) { steps = sn; syncSteps = sn; log.log("이미 " + sn + "칸 올라간 상태에서 출발"); }
        }

        // ── 캐릭터(빨간 옷) 머리 위치로 발밑 칸 바로 찾기 → 화면이 멈추길 기다리지 않고 위치 맞춤
        //    (서 있을 때 머리 꼭대기 = 발밑 칸 중심보다 159px 위, 가로 2px 오른쪽. 폰 화면 46장에서 편차 1px)
        double tTap0 = Math.max(tLastTap, touch != null ? touch.lastExec() : -9.0);
        double[] csAll = (CHAR_SYNC && steps > 0) ? charStair(px, pw, ph) : null;
        charNow = csAll;
        if (CHAR_SYNC && steps > 0 && qlen == 0 && scoreNow == steps && now - tTap0 > 0.08 && endW != null && syncSteps != steps) {
            double[] cs = csAll;
            if (cs != null) {
                double hwx = cs[0] - cam[0], hwy = cs[1] - cam[1], swx = cs[2] - cam[0], swy = cs[3] - cam[1];
                boolean stable = lastChar != null && Math.abs(lastChar[0] - hwx) + Math.abs(lastChar[1] - hwy) < 5
                        && Math.abs(lastChar[2] - swx) + Math.abs(lastChar[3] - swy) < 8 && lastCharSteps == steps;
                lastChar = new double[]{hwx, hwy, swx, swy}; lastCharSteps = steps;
                if (stable) {
                    double d = Math.abs(swx - endW[0]) + Math.abs(swy - endW[1]);
                    if (d > 25) {
                        log.log(String.format(java.util.Locale.US, "캐릭터 위치로 바로잡음 (%.0fpx 차이, 칸%d)", d, steps));
                        if (d >= 60) lostPx = (int) d;
                    }
                    endW = new double[]{swx, swy};
                    syncSteps = steps;
                    charSyncs++;
                }
            } else lastChar = null;
        } else lastChar = null;

        // ── 눌렀는데 게임이 안 받아준 탭 되돌리기 (v1.24)
        //    31584칸 판: 31575칸에서 탭 하나가 안 먹혀 봇이 센 칸수가 점수보다 1 많은 채로 진행 →
        //    캐릭터 위치 바로잡기가 꺼지고, 마지막엔 '아직 1칸 남았다'고 기다리다 게이지가 다 닳아 죽음
        if (scoreNow != lastScoreSeen) { lastScoreSeen = scoreNow; lastScoreT = now; }
        if (LOST_FIX && started && endW != null && scoreNow > 0 && touch != null && touch.qlen() == 0) {
            int lostN = steps - scoreNow;
            double sinceExec = now - Math.max(tLastTap, touch.lastExec());
            if (lostN >= 1 && lostN <= 3 && lostN <= hist.size() && sinceExec > 0.3 && now - lastScoreT > 0.3) {
                int sumD = 0;
                for (int i = 0; i < lostN; i++) sumD += hist.remove(hist.size() - 1);
                endW = new double[]{endW[0] - sumD * StairsVision.DX, endW[1] + lostN * StairsVision.DY};
                steps = scoreNow;
                runBuf.clear(); runPrevE = null;
                lostTaps += lostN;
                log.log(String.format(java.util.Locale.US, "탭 %d개가 안 먹힘 (점수 %d에서 멈춤) → 칸수 되돌리고 다시 누름", lostN, scoreNow));
            }
        }

        // ── 달리는 중 캐릭터 머리로 '한 칸 어긋남' 잡기 (v1.21)
        //    머리는 항상 점수 칸(화면에 표시된 점수만큼 올라간 칸) 기준 (0, -136) 근처 (게임 3523칸 7436장: 가로 편차 12px).
        //    카메라가 계단 한 칸만큼 착각하면 머리가 (±55, ±30) 만큼 꾸준히 어긋나 보임 → 최근 6장 중앙값으로 판단해 바로잡음.
        if (RUN_FIX && started && endW != null && steps > 0) {
            if (runPrevE != null && Math.abs(endW[0] - (runPrevE[0] + runTapX)) + Math.abs(endW[1] - (runPrevE[1] + runTapY)) > 6) runBuf.clear();
            runPrevE = new double[]{endW[0], endW[1]}; runTapX = 0; runTapY = 0;
            boolean scOk = scoreNow >= 0 && steps - scoreNow >= 0 && steps - scoreNow <= hist.size();
            if (headNow != null && scOk) {
                int k2 = steps - scoreNow, hs2 = 0;
                for (int i = hist.size() - k2; i < hist.size(); i++) hs2 += hist.get(i);
                double scx = endW[0] + cam[0] - hs2 * StairsVision.DX, scy = endW[1] + cam[1] + k2 * StairsVision.DY;
                runBuf.add(new double[]{now, headNow[0] - scx, headNow[1] - scy});
                while (runBuf.size() > 6 || (!runBuf.isEmpty() && now - runBuf.peekFirst()[0] > 0.6)) runBuf.pollFirst();
                if (runBuf.size() == 6 && now - lastRunFix > 0.3) {
                    double[] xs = new double[6], ys = new double[6]; int i = 0;
                    for (double[] b : runBuf) { xs[i] = b[1]; ys[i] = b[2]; i++; }
                    java.util.Arrays.sort(xs); java.util.Arrays.sort(ys);
                    double mx = (xs[2] + xs[3]) / 2, my = (ys[2] + ys[3]) / 2 + 136;
                    if (Math.abs(mx) > 33) {
                        for (int sx_ = -1; sx_ <= 1; sx_ += 2) for (int sy_ = -1; sy_ <= 1; sy_ += 2) {
                            double vx = sx_ * StairsVision.DX, vy = sy_ * StairsVision.DY;
                            if (Math.abs(mx - vx) <= 22 && Math.abs(my - vy) <= 14 && now - lastRunFix > 0.3) {
                                endW = new double[]{endW[0] + vx, endW[1] + vy};
                                runPrevE = new double[]{endW[0], endW[1]};
                                runBuf.clear(); lastRunFix = now; runFixes++; lostPx = 85;
                                log.log(String.format(java.util.Locale.US, "달리는 중 캐릭터가 한 칸 어긋남 → 바로잡음 (%+.0f,%+.0f), 칸%d 점수%d", vx, vy, steps, scoreNow));
                            }
                        }
                    }
                }
            }
        }

        // ── 위치 다시 맞추기
        double tTap = Math.max(tLastTap, touch != null ? touch.lastExec() : -9.0);
        double maxDts = 0;
        for (int i = 0; i < Math.min(6, dtsN); i++) maxDts = Math.max(maxDts, dts[i]);
        double[] c0 = null;
        if (steps > 0 && qlen == 0 && fineStill >= 3 && now - tTap > 0.25 && scoreStill >= 3) c0 = nearestTo(V.blocks, fx, fy);
        boolean fast = c0 != null && c0[0] <= 6 && maxDts < Math.max(0.045, 1.5 * medDt);
        boolean done = scoreNow >= 0 && scoreNow == steps;
        if (done && steps > 0 && qlen == 0 && fineStill >= 2 && now - tTap > 0.12 && maxDts < Math.max(0.06, 1.8 * medDt)) {
            if (c0 == null) c0 = nearestTo(V.blocks, fx, fy);
            if (c0 != null && c0[0] <= 6) fast = true;
        }
        if (steps > 0 && qlen == 0 && (fineStill >= 3 || (fast && done)) && (fast || (now - tTap > 0.45 && scoreStill >= 6))) {
            double[] c = c0 != null ? c0 : nearestTo(V.blocks, fx, fy);
            boolean wait = false;
            if (c != null && c[0] >= 8 && c[0] < 22 && now - tTap < 1.2) wait = true;
            else if (!(c != null && c[0] < 22)) c = new double[]{0, fx, fy};
            if (!wait) {
                double nx = c[1] - cam[0], ny = c[2] - cam[1];
                if (endW != null && Math.abs(nx - endW[0]) + Math.abs(ny - endW[1]) >= 60)
                    lostPx = (int) (Math.abs(nx - endW[0]) + Math.abs(ny - endW[1]));
                if (endW == null || Math.abs(nx - endW[0]) + Math.abs(ny - endW[1]) > 25) {
                    if (endW != null) log.log(String.format(java.util.Locale.US, "위치 다시 맞춤 (예상과 %.0fpx 차이, 예상 화면(%.0f,%.0f) → 캐릭 칸(%.0f,%.0f), 칸%d 점수%d)",
                            Math.abs(nx - endW[0]) + Math.abs(ny - endW[1]), endW[0] + cam[0], endW[1] + cam[1], c[1], c[2], steps, scoreNow));
                }
                endW = new double[]{nx, ny};
                syncSteps = steps;
                learnShapes(c[1], c[2]);
                double cx_ = c[1], cy_ = c[2];
                if (steps >= 3 && Plan.plan(V, cx_, cy_, 1, 4, 0.7, null, null, null).isEmpty()) {
                    double n1 = V.score(cx_ + StairsVision.DX, cy_ - StairsVision.DY), n2 = V.score(cx_ - StairsVision.DX, cy_ - StairsVision.DY);
                    if (Math.max(n1, n2) < StairsVision.THR) {
                        double[] nt = Plan.newThemeStep(V, cx_, cy_);
                        if (nt != null && V.addShape(nt[1], nt[2])) {
                            V.match();
                            log.log("다음 칸 색이 바뀜 → 새 모양 등록 (모양 " + V.bank.size() + "개)");
                        }
                    }
                }
            }
        }
        if (endW == null) { kind = "위치 찾는 중"; return; }
        if (qlen >= queueMax) { kind = "누르는 중 (줄 " + qlen + ")"; return; }
        double ex = endW[0] + cam[0], ey = endW[1] + cam[1];
        double[] nb = V.near(ex, ey, 14);
        boolean endClear = nb != null && nb[0] <= 6;
        if (nb != null) { ex = nb[1]; ey = nb[2]; endW = new double[]{ex - cam[0], ey - cam[1]}; }
        if (!(30 <= ex && ex <= W - 30 && 0.12 * H <= ey && ey <= 0.76 * H)) { kind = "줄 끝이 화면 밖 (줄 " + qlen + ")"; return; }
        int need = queueMax - qlen;
        // 캐릭터의 실제 화면 위치: 줄 끝에서 아직 안 올라간 칸만큼 되돌림 (카메라가 늦게 따라와 F 자리가 아닐 수 있음)
        int doneN = (scoreNow >= 0 && steps - scoreNow >= 0 && steps - scoreNow <= hist.size()) ? scoreNow : Math.max(0, steps - qlen);
        int kk = Math.max(0, Math.min(hist.size(), steps - doneN));
        int hs = 0;
        for (int i = hist.size() - kk; i < hist.size(); i++) hs += hist.get(i);
        final double hx = ex - hs * StairsVision.DX, hy = ey + kk * StairsVision.DY;
        List<Integer> fresh = Plan.plan(V, ex, ey, need, 4, steps == 0 ? 0.55 : evid, 0.6, new double[]{hx, hy}, 0.95);
        if (fresh.isEmpty() && Math.abs(hx - fx) + Math.abs(hy - fy) > 8)
            fresh = Plan.plan(V, ex, ey, need, 4, steps == 0 ? 0.55 : evid, 0.6, new double[]{fx, fy}, 0.95);
        if (steps == 0 && forceFirst != null && (fresh.isEmpty() || fresh.get(0) != (int) forceFirst)) {
            fresh = new ArrayList<>();
            fresh.add(forceFirst);
        }
        if (steps > 0) forceFirst = null;
        // 멈춰서 위치를 맞추려고 기다리던 중이면, 캐릭터 발밑으로 위치를 맞추기 전에는 새로 누르지 않음
        // (화면이 캐릭터를 따라 크게 움직이는 동안 한 칸 어긋난 자리에서 계산하면 반대 방향을 누름)
        boolean holdSync = SYNC_HOLD && qlen == 0 && waitSync == steps && scoreNow == steps && now - waitSince < 0.8;
        // 줄을 다 누른 뒤 화면이 캐릭터를 따라 크게 움직이는 중에 '방향 바꾸기'부터 누르려 하면,
        // 화면이 멈춰 발밑 칸으로 위치를 맞출 때까지 잠깐 기다림 (죽는 칸은 거의 다 방향 바뀌는 칸)
        int lastDir = hist.isEmpty() ? facing : hist.get(hist.size() - 1);
        double sinceTap = now - Math.max(tLastTap, touch != null ? touch.lastExec() : -9.0);
        if (SYNC_HOLD && !holdSync && qlen == 0 && scoreNow == steps && syncSteps != steps && fineStill < 2
                && !fresh.isEmpty() && fresh.get(0) != lastDir && sinceTap < 0.6) {
            holdSync = true;
        }
        if (syncSteps != steps && steps > 0 && ((fresh.isEmpty() && qlen == 0) || (waitSync == steps && !endClear) || holdSync)) {
            if (waitSync != steps) waitSince = now;
            waitSync = steps;
            kind = "다음 칸 가림 → 위치 맞추는 중";
            return;
        }
        // 지도로 길 잇기
        double x = endW[0], y = endW[1];
        List<Integer> mpath = new ArrayList<>();
        for (int k = 0; k < need; k++) {
            List<Integer> hit = new ArrayList<>();
            for (int s_ = 1; s_ >= -1; s_ -= 2) {
                for (double[] e : wmap)
                    if (Math.abs(e[0] - (x + s_ * StairsVision.DX)) + Math.abs(e[1] - (y - StairsVision.DY)) < 18) { hit.add(s_); break; }
            }
            if (hit.size() != 1) break;
            double ox = x - hit.get(0) * StairsVision.DX + cam[0], oy = y - StairsVision.DY + cam[1];
            if (!(30 <= ox && ox <= W - 30 && 0.10 * H <= oy && oy <= 0.76 * H)) break;
            mpath.add(hit.get(0));
            x += hit.get(0) * StairsVision.DX;
            y -= StairsVision.DY;
        }
        List<Integer> full = new ArrayList<>();
        double px_ = ex, py_ = ey;
        for (int i = 0; i < Math.max(fresh.size(), mpath.size()); i++) {
            Integer a = fresh.size() > i ? fresh.get(i) : null, b = mpath.size() > i ? mpath.get(i) : null;
            if (a != null && b != null && !a.equals(b)) break;
            int d = a != null ? a : b;
            px_ += d * StairsVision.DX;
            py_ -= StairsVision.DY;
            if (fresh.size() <= i) {
                boolean hidden = (Math.abs(px_ - fx) < 45 && fy - 130 < py_ && py_ < fy + 40)
                        || (Math.abs(px_ - hx) < 45 && hy - 130 < py_ && py_ < hy + 40);
                if (!hidden && V.score(px_, py_) < 0.6) break;
            }
            full.add(d);
        }
        dbg = String.format(java.util.Locale.US, "end(%.0f,%.0f) cam(%.0f,%.0f) 캐릭(%.0f,%.0f) 화면길%s 지도길%s 계단%d 정지%d",
                ex, ey, cam[0], cam[1], hx, hy, arrStr(fresh), arrStr(mpath), V.blocks.size(), fineStill);
        double tTap2 = Math.max(tLastTap, touch != null ? touch.lastExec() : -9.0);
        double stuck = now - tTap2;
        double[] cf = nearestTo(V.blocks, fx, fy);
        boolean early = done && stuck > earlyStuck && fineStill >= 2 && syncSteps == steps && cf != null && cf[0] <= 8;
        if (full.isEmpty() && qlen == 0 && steps > 0 && ((stuck > lateStuck && fineStill >= 3) || early)) {
            double[] c = nearestTo(V.blocks, fx, fy);
            double bx = (c != null && c[0] <= 10) ? c[1] : fx, by = (c != null && c[0] <= 10) ? c[2] : fy;
            double[] scd = new double[3];
            boolean edgeUnknown = Plan.EDGE && (!Plan.onScr(V, bx + StairsVision.DX, by - StairsVision.DY) || !Plan.onScr(V, bx - StairsVision.DX, by - StairsVision.DY));
            if (!edgeUnknown) for (int d = -1; d <= 1; d += 2) {
                double a = V.score(bx + d * StairsVision.DX, by - StairsVision.DY);
                double b = V.score(bx + 2 * d * StairsVision.DX, by - 2 * StairsVision.DY);
                double cc = colorScore(px, pw, ph, bx + d * StairsVision.DX, by - StairsVision.DY, W);
                scd[d + 1] = Math.max(a, 0) + 0.6 * Math.max(b, 0) + cc;
            }
            int best = scd[2] >= scd[0] ? 1 : -1;
            double sb = scd[best + 1], margin = sb - scd[-best + 1];
            boolean late = stuck > lateStuck && fineStill >= 3;
            if (!edgeUnknown && ((late && sb > lateBest && margin > lateMargin) || (stuck > giveupStuck && margin > giveupMargin) || (!late && sb > 0.6 && margin > 0.3))) {
                full.add(best);
                endW = new double[]{bx - cam[0], by - cam[1]};
                syncSteps = steps;
                log.log(String.format("다음 칸이 잘 안 보여 느슨하게 판단 → %s (%.1f초 막힘)", best > 0 ? "→" : "←", stuck));
            }
        }
        if (full.isEmpty()) { kind = qlen == 0 ? "다음 칸 안 보임" : "누르는 중 (줄 " + qlen + ")"; return; }
        tLastTap = now;
        int sum = 0;
        StringBuilder ar = new StringBuilder();
        for (int d : full) {
            press(touch, d);
            hist.add(d);
            steps++;
            sum += d;
            ar.append(d > 0 ? "→" : "←");
        }
        endW = new double[]{endW[0] + sum * StairsVision.DX, endW[1] - full.size() * StairsVision.DY};
        runTapX += sum * StairsVision.DX; runTapY -= full.size() * StairsVision.DY;
        if (steps > 2) firstConf = false;
        kind = ar + " (줄 " + (qlen + full.size()) + ", 누적 " + steps + ")";
    }

    /** 카메라가 계단 한 칸만큼 통째로 밀렸는지(직선 구간에서 생기는 착각) 지도와 맞춰 보고 바로잡음 */
    public int aliasFixes = 0;
    public static boolean SYNC_HOLD = System.getenv("HOLD") != null;
    private double waitSince = -9;
    public static boolean NOLEARN = System.getenv("NOLEARN") != null;
    public static boolean ALIAS_MAP = System.getenv("ALIASMAP") != null;
    public static boolean DBG_ALIAS = System.getenv("DBG_ALIAS") != null;
    private void aliasFix(double now) {
        if (wmap.size() < 6) return;
        double[][] hyp = {{0, 0}, {StairsVision.DX, StairsVision.DY}, {-StairsVision.DX, -StairsVision.DY},
                {-StairsVision.DX, StairsVision.DY}, {StairsVision.DX, -StairsVision.DY}};
        int[] n = new int[hyp.length];
        int tot = 0;
        for (double[] b : V.blocks) {
            if (b[2] < 0.85) continue;
            tot++;
            for (int h = 0; h < hyp.length; h++) {
                double wx = b[0] - cam[0] - hyp[h][0], wy = b[1] - cam[1] - hyp[h][1];
                for (double[] e : wmap)
                    if (now - e[3] > 0.15 && Math.abs(e[0] - wx) + Math.abs(e[1] - wy) < 12) { n[h]++; break; }
            }
        }
        if (DBG_ALIAS) log.log(String.format(java.util.Locale.US, "%.3f alias n=%s tot=%d map=%d", now, java.util.Arrays.toString(n), tot, wmap.size()));
        int bh = 0;
        for (int h = 1; h < hyp.length; h++) if (n[h] > n[bh]) bh = h;
        if (bh != 0 && n[bh] >= n[0] + 3 && n[bh] >= 0.6 * tot) {
            cam[0] += hyp[bh][0];
            cam[1] += hyp[bh][1];
            aliasFixes++;
            log.log(String.format(java.util.Locale.US, "카메라 한 칸 착각 바로잡음 (%+.0f,%+.0f) 맞는 계단 %d→%d/%d", hyp[bh][0], hyp[bh][1], n[0], n[bh], tot));
        }
    }

    public static boolean CHAR_SYNC = System.getenv("NOCHAR") == null;
    public static boolean CHAR_DBG = System.getenv("CHARDBG") != null;
    public int charSyncs = 0;
    /** 매 화면 상태 한 줄 (판 전체 기록용): 실제 화면 기준 줄끝·카메라·캐릭 머리 */
    public String frameState() {
        String e = endW == null ? "-" : String.format(java.util.Locale.US, "%.0f,%.0f", endW[0] + cam[0], endW[1] + cam[1]);
        String c = charNow == null ? "-" : String.format(java.util.Locale.US, "%.0f,%.0f/%.0f,%.0f", charNow[0], charNow[1], charNow[2], charNow[3]);
        return String.format(java.util.Locale.US, "e %s c %.1f,%.1f h %s f%d", e, cam[0], cam[1], c, fineStill);
    }
    private double[] lastChar = null;
    public static boolean RUN_FIX = System.getenv("NORUNFIX") == null;
    private final java.util.ArrayDeque<double[]> runBuf = new java.util.ArrayDeque<>();
    private double[] runPrevE = null, headNow = null;
    private double runTapX = 0, runTapY = 0, lastRunFix = -9;
    public static boolean LOST_FIX = false;   // v1.24 안 먹힌 탭 되돌리기: 신기록(v1.23) 기준 유지 위해 꺼 둠
    public int runFixes = 0, lostTaps = 0;
    private int lastScoreSeen = -9;
    private double lastScoreT = 0;
    private double[] charNow = null;
    private int lastCharSteps = -1;
    private boolean[] cmask; private int[] cq;
    /** 빨간 옷 캐릭터 찾기 → {머리x, 머리y, 발밑칸x, 발밑칸y} (화면 좌표) 또는 null */
    public double[] charStair(int[] px, int pw, int ph) {
        double sc = pw / 360.0;
        int y0 = (int) (0.22 * ph), y1 = (int) (0.76 * ph);
        int gw = pw / 2, gh = (y1 - y0) / 2;
        if (cmask == null || cmask.length != gw * gh) { cmask = new boolean[gw * gh]; cq = new int[gw * gh]; }
        for (int gy = 0; gy < gh; gy++)
            for (int gx = 0; gx < gw; gx++) {
                int c = px[(y0 + 2 * gy) * pw + 2 * gx];
                int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
                cmask[gy * gw + gx] = r > 140 && g < 90 && b < 90 && r - g > 70;
            }
        int bestA = 0, bx0 = 0, bx1 = 0, by0 = 0, by1 = 0;
        for (int i = 0; i < gw * gh; i++) {
            if (!cmask[i]) continue;
            int h = 0, t = 0; cq[t++] = i; cmask[i] = false;
            int mnx = 1 << 30, mxx = -1, mny = 1 << 30, mxy = -1, a = 0;
            while (h < t) {
                int j = cq[h++]; int x = j % gw, y = j / gw; a++;
                mnx = Math.min(mnx, x); mxx = Math.max(mxx, x); mny = Math.min(mny, y); mxy = Math.max(mxy, y);
                for (int dy = -1; dy <= 1; dy++) for (int dx = -1; dx <= 1; dx++) {
                    int xx = x + dx, yy = y + dy;
                    if (xx < 0 || yy < 0 || xx >= gw || yy >= gh) continue;
                    int k = yy * gw + xx;
                    if (cmask[k]) { cmask[k] = false; cq[t++] = k; }
                }
            }
            if (a > bestA) { bestA = a; bx0 = mnx; bx1 = mxx; by0 = mny; by1 = mxy; }
        }
        headNow = null;
        if (bestA < 150 * sc * sc || (by1 - by0) * 2 < 40 * sc) return null;
        double hx = (bx0 + bx1 + 1) * 1.0, hy = y0 + 2.0 * by0;      // 원래 좌표 (격자 2px)
        headNow = new double[]{hx, hy};
        double sx = hx - 2 * sc, sy = hy + 159 * sc;
        double[] best = null; double bd = 1e9;
        for (double[] b : V.blocks) {
            if (Math.abs(b[0] - sx) < 14 * sc && Math.abs(b[1] - sy) < 10 * sc) {
                double d = Math.abs(b[0] - sx) + Math.abs(b[1] - sy);
                if (d < bd) { bd = d; best = b; }
            }
        }
        if (CHAR_DBG) {
            double[] nb = null; double nd = 1e9;
            for (double[] b : V.blocks) { double d = Math.abs(b[0] - sx) + Math.abs(b[1] - sy); if (d < nd) { nd = d; nb = b; } }
            System.err.printf(java.util.Locale.US, "CHAR head(%.0f,%.0f) h=%d area=%d want(%.0f,%.0f) nearest(%s)%n", hx, hy, (by1 - by0) * 2, bestA, sx, sy, nb == null ? "-" : String.format(java.util.Locale.US, "%.0f,%.0f", nb[0], nb[1]));
        }
        if (best == null) return null;
        return new double[]{hx, hy, best[0], best[1]};
    }

    private static String arrStr(List<Integer> l) {
        StringBuilder b = new StringBuilder("[");
        for (int d : l) b.append(d > 0 ? "R" : "L");
        return b.append("]").toString();
    }

    static double colorScore(int[] px, int pw, int ph, double x, double y, int W) {
        double k = pw / (double) W;
        int x0 = (int) ((x - 13) * k), x1 = (int) ((x + 13) * k);
        int y0 = (int) ((y - 6) * k), y1 = (int) ((y + 6) * k);
        if (x0 < 0 || y0 < 0 || x1 > pw || y1 > ph) return 0.0;
        int n = 0, br = 0;
        for (int yy = y0; yy < y1; yy++)
            for (int xx = x0; xx < x1; xx++) {
                int c = px[yy * pw + xx];
                int m = Math.max((c >> 16) & 255, Math.max((c >> 8) & 255, c & 255));
                n++;
                if (m > 170) br++;
            }
        if (n == 0) return 0.0;
        int ra = Math.max(0, y0 - (int) (10 * k));
        int n2 = 0, br2 = 0;
        for (int yy = ra; yy < y0; yy++)
            for (int xx = x0; xx < x1; xx++) {
                int c = px[yy * pw + xx];
                int m = Math.max((c >> 16) & 255, Math.max((c >> 8) & 255, c & 255));
                n2++;
                if (m > 170) br2++;
            }
        double bright = br / (double) n, above = n2 > 0 ? br2 / (double) n2 : 0.0;
        return Math.max(0.0, Math.min(0.5, 0.5 * (bright - 0.6 * above)));
    }

    /** 계단 색/무늬가 바뀌면 새 모양 등록: 방금 밟고 온 칸 → 안 되면 지금 칸 */
    private void learnShapes(double cx, double cy) {
        if (steps < 3 || hist.isEmpty()) return;
        boolean stuck = Plan.plan(V, cx, cy, 1, 4, 0.7, null, null, null).isEmpty();
        List<double[]> spots = new ArrayList<>();
        spots.add(new double[]{cx - hist.get(hist.size() - 1) * StairsVision.DX, cy + StairsVision.DY});
        if (stuck) spots.add(new double[]{cx, cy});
        for (double[] q : spots) {
            if (!NOLEARN && V.score(q[0], q[1], 4) < StairsVision.THR && V.addShape(q[0], q[1])) {
                V.match();
                float[] t = V.bank.get(V.bank.size() - 1);
                double[] best = null;
                for (int kk = 1; kk < 5; kk++)
                    for (int sx = -kk; sx <= kk; sx += 2) {
                        double x = q[0] + sx * StairsVision.DX, y = q[1] - kk * StairsVision.DY;
                        double v = V.scoreWith(t, x, y, 3);
                        if (v > 0.4 && (best == null || v + 0.05 * kk > best[0])) best = new double[]{v + 0.05 * kk, x, y};
                    }
                if (best != null && V.addShape(best[1], best[2])) {
                    if (q[0] == cx && q[1] == cy) V.popShape(-2);
                    V.match();
                }
                log.log("계단 모양이 바뀜 → 새 모양 등록 (모양 " + V.bank.size() + "개)");
                break;
            }
        }
    }

    private static double median(List<double[]> l, int idx) {
        double[] v = new double[l.size()];
        for (int i = 0; i < v.length; i++) v[i] = l.get(i)[idx];
        java.util.Arrays.sort(v);
        int n = v.length;
        return n % 2 == 1 ? v[n / 2] : 0.5 * (v[n / 2 - 1] + v[n / 2]);
    }
}
