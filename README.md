# 계단 봇 (안드로이드, v1.1)

무한의 계단 자동 플레이. PC 계단 봇(솔로 최종판 2673칸 / 대결판 7전 7승)을 그대로 옮김.

화면 위 떠있는 버튼: ▶/■ 시작·정지 · **솔로/대결** 모드 전환 · ✕ 종료

- 솔로: 최대 8칸까지 미리 눌러 빠르게
- 대결: 최대 5칸, 더 확실할 때만 눌러 안전하게
- 분홍 GEM / 금색 GOLD 이벤트 계단 인식
- 점수 숫자를 읽어 캐릭터가 다 올라갔는지 확인
- 캐릭터에 가린 칸: 캐릭터의 실제 위치로 판단 (PC 6528칸 버전과 같음)
- 보너스: 게임 오버 화면의 활성 B 버튼 자동 누름 → 보너스 화면에서 손가락 10개로 BONUS 버튼 연타
- 기록: 폰의 Android/data/com.stairsbot/files/stairs_*.txt (PC 의 pull_stairs_log.bat 으로 가져옴)

빌드: GitHub 에 올리면 Actions 가 APK 를 만들어 Releases 의 `latest` 에 올립니다.
(build.yml 은 `.github/workflows/build.yml` 경로로 올려야 합니다)
