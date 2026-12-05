package com.stairsbot;

import android.app.Activity;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** 설정 화면: ① 다른 앱 위에 표시 ② 접근성(터치) ③ 화면 캡처 허용 후 시작 */
public class MainActivity extends Activity {
    private static final int REQ_CAPTURE = 1;
    private TextView info;
    private Button bOverlay, bAcc, bStart;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(40, 60, 40, 40);
        TextView t = new TextView(this);
        t.setTextSize(22);
        t.setText("계단 봇 (무한의 계단)");
        info = new TextView(this);
        info.setTextSize(15);
        info.setPadding(0, 20, 0, 30);
        bOverlay = new Button(this);
        bAcc = new Button(this);
        bStart = new Button(this);
        bOverlay.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()))));
        bAcc.setOnClickListener(v -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        bStart.setOnClickListener(v -> start());
        TextView help = new TextView(this);
        help.setTextSize(14);
        help.setPadding(0, 30, 0, 0);
        help.setText("사용법\n"
                + "1. 위 1·2번 권한을 켭니다. (PC 의 install_stairs.bat 으로 설치했다면 자동으로 켜져 있어요)\n"
                + "   (접근성 목록의 '설치된 앱'에서 '계단 봇'을 켜세요. 켤 수 없다고 나오면 "
                + "설정 → 애플리케이션 → 계단 봇 → 오른쪽 위 ⋮ → '제한된 설정 허용' 후 다시)\n"
                + "2. '봇 시작'을 누르고 화면 녹화를 허용합니다 ('전체 화면' 선택).\n"
                + "3. 무한의 계단을 열고, 왼쪽 위 ▶ 버튼을 누르면 시작, ■ 정지, ✕ 종료.\n"
                + "4. '솔로/대결' 버튼으로 모드를 고릅니다. 대결은 조금 더 조심해서(미리 5칸까지만) 오릅니다.\n"
                + "5. 기본 캐릭터 기준으로 맞춰져 있습니다. 시작 화면에서 ▶ 를 누르고 기다리면 알아서 출발합니다.\n"
                + "6. 버튼 상자는 글자 부분을 끌어 옮길 수 있습니다. 화면 맨 위(광고 줄)에 두세요 — "
                + "계단·점수·아래 버튼을 가리면 인식을 방해합니다.");
        l.addView(t);
        l.addView(info);
        l.addView(bOverlay);
        l.addView(bAcc);
        l.addView(bStart);
        l.addView(help);
        ScrollView sv = new ScrollView(this);
        sv.addView(l);
        setContentView(sv);
        if (Build.VERSION.SDK_INT >= 33)
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 2);
    }

    @Override
    protected void onResume() {
        super.onResume();
        boolean ov = Settings.canDrawOverlays(this), acc = TouchService.I != null;
        bOverlay.setText((ov ? "✔ " : "") + "1. 다른 앱 위에 표시 허용");
        bAcc.setText((acc ? "✔ " : "") + "2. 접근성(터치) 켜기");
        bStart.setText(BotService.alive ? "봇 실행 중 (게임으로 가세요)" : "3. 봇 시작");
        info.setText(ov && acc ? "준비 완료. '봇 시작'을 누르세요." : "1, 2번 권한을 먼저 켜 주세요.");
    }

    private void start() {
        if (!Settings.canDrawOverlays(this) || TouchService.I == null) {
            Toast.makeText(this, "1, 2번 권한을 먼저 켜 주세요", Toast.LENGTH_LONG).show();
            return;
        }
        if (BotService.alive) { moveTaskToBack(true); return; }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_CAPTURE) return;
        if (res != RESULT_OK || data == null) {
            Toast.makeText(this, "화면 녹화를 허용해야 봇이 화면을 볼 수 있어요", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, BotService.class).putExtra("code", res).putExtra("data", data);
        startForegroundService(i);
        Toast.makeText(this, "게임을 열고 왼쪽 위 ▶ 를 누르세요", Toast.LENGTH_LONG).show();
        moveTaskToBack(true);
    }

}
