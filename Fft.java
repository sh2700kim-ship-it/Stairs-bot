package com.stairsbot.core;

/** 2차원 FFT (크기 2의 거듭제곱) — 카메라 이동량(위상 상관) 계산용 */
public final class Fft {
    private final int n;
    private final double[] cos, sin;
    private final int[] rev;

    public Fft(int n) {
        this.n = n;
        cos = new double[n / 2];
        sin = new double[n / 2];
        for (int i = 0; i < n / 2; i++) {
            cos[i] = Math.cos(2 * Math.PI * i / n);
            sin[i] = Math.sin(2 * Math.PI * i / n);
        }
        rev = new int[n];
        int bits = Integer.numberOfTrailingZeros(n);
        for (int i = 0; i < n; i++) rev[i] = Integer.reverse(i) >>> (32 - bits);
    }

    /** 1차원 FFT (제자리). inverse 면 부호만 바꿈 (나누기 없음) */
    public void fft(double[] re, double[] im, int off, int stride, boolean inverse) {
        for (int i = 0; i < n; i++) {
            int j = rev[i];
            if (j > i) {
                int a = off + i * stride, b = off + j * stride;
                double t = re[a]; re[a] = re[b]; re[b] = t;
                t = im[a]; im[a] = im[b]; im[b] = t;
            }
        }
        double sg = inverse ? 1 : -1;
        for (int len = 2; len <= n; len <<= 1) {
            int half = len >> 1, step = n / len;
            for (int i = 0; i < n; i += len) {
                for (int k = 0; k < half; k++) {
                    double wr = cos[k * step], wi = sg * sin[k * step];
                    int a = off + (i + k) * stride, b = off + (i + k + half) * stride;
                    double xr = re[b] * wr - im[b] * wi, xi = re[b] * wi + im[b] * wr;
                    re[b] = re[a] - xr; im[b] = im[a] - xi;
                    re[a] += xr; im[a] += xi;
                }
            }
        }
    }

    /** rows x cols (각각 2의 거듭제곱) 2차원 FFT */
    public static void fft2(double[] re, double[] im, int rows, int cols, Fft fr, Fft fc, boolean inverse) {
        for (int y = 0; y < rows; y++) fc.fft(re, im, y * cols, 1, inverse);
        for (int x = 0; x < cols; x++) fr.fft(re, im, x, cols, inverse);
    }
}
