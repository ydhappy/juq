#!/usr/bin/env bash
# 360도(juq) 3단계 — 에뮬레이터 위에서 설치·권한·Maestro·logcat 판정까지 한 번에.
#
# 이 파일이 워크플로 밖에 있는 이유:
#   ReactiveCircus/android-emulator-runner 의 `script:` 는 입력한 줄을 **한 줄씩 따로** 실행한다
#   (로그: `[command]/usr/bin/sh -c <한 줄>`). 그래서 워크플로에 여러 줄 스크립트를 넣으면
#   `. dist/meta.env` 로 읽은 변수가 다음 줄에 남지 않고, 함수·if 블록도 각 줄이 따로 떨어져
#   "패키지명이 비어 있다"로 끝난다(2026-12-06 첫 3단계 실행이 그렇게 실패했다).
#   그래서 워크플로는 `script: bash scripts/emulator-smoke.sh` 한 줄만 두고, 로직은 이 파일에 둔다.
#   덕분에 판정 규칙을 고칠 때 워크플로(권한상 웹에서만 커밋 가능)를 다시 손대지 않아도 된다.
#
# 입력(워크플로 step env):
#   GRANT_OVERLAY      true 면 SYSTEM_ALERT_WINDOW 를 허용한다(360도는 필수)
#   MAESTRO_FLOW       기본 .maestro/maestro-smoke.yaml
#   INPUT_PACKAGE_NAME 워크플로 입력값(비우면 dist/meta.env 의 패키지명)
#   API_LEVEL, RUNS_ON 요약 표기용
#
# 산출물(ci-artifacts/): Maestro JUnit·스크린샷, 마지막 화면, logcat(main·events),
#   FATAL 블록, dumpsys(activity·package·window), JuqOverlay 로그
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

META="dist/meta.env"
APK="dist/app.apk"
FLOW="${MAESTRO_FLOW:-.maestro/maestro-smoke.yaml}"

section() { printf '\n=== %s ===\n' "$1"; }
count() {
  local c
  c=$(grep -c -E "$1" "$2" 2>/dev/null)
  echo "${c:-0}"
}
fail() { echo "::error::$*"; exit 1; }

# ── 패키지명: 워크플로 입력 → dist/meta.env (파일을 source 하지 않고 읽는다)
PKG="${INPUT_PACKAGE_NAME:-}"
if [ -z "$PKG" ] && [ -f "$META" ]; then
  PKG=$(sed -n 's/^PACKAGE_NAME=//p' "$META" | head -n 1)
fi
[ -n "$PKG" ] || fail "패키지명이 비어 있다 (dist/meta.env 확인)"
[ -f "$APK" ] || fail "APK 가 없다: $APK"

section "0) 기기 상태"
adb devices
adb shell getprop ro.build.version.sdk || true
adb shell getprop ro.product.cpu.abi || true

section "1) APK 설치 — $APK ($PKG)"
adb wait-for-device
adb install -r -t -g "$APK" || fail "APK 설치 실패"
if ! adb shell pm list packages | grep -qF "package:$PKG"; then
  echo "::error::설치했는데 $PKG 가 기기에 없다"
  adb shell pm list packages | grep -i "$(printf '%s' "$PKG" | cut -d. -f1)" || true
  exit 1
fi

section "2) 특수 권한 (오버레이 앱 옵션)"
if [ "${GRANT_OVERLAY:-false}" = "true" ]; then
  if adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow; then
    echo "SYSTEM_ALERT_WINDOW: allow"
  else
    echo "::warning::SYSTEM_ALERT_WINDOW 를 켜지 못했다 (매니페스트에 권한이 없을 수 있다)"
  fi
  adb shell appops get "$PKG" SYSTEM_ALERT_WINDOW || true
fi
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS 2>/dev/null || true

section "3) logcat 비우기 (지금부터의 로그만 판정한다)"
adb logcat -c || true
adb logcat -b events -c || true

section "4) Maestro — $FLOW"
export PATH="$HOME/.maestro/bin:$PATH"
maestro --version
mkdir -p ci-artifacts/maestro
maestro test "$FLOW" \
  -e APP_ID="$PKG" \
  --test-output-dir ci-artifacts/maestro \
  --format JUNIT --output ci-artifacts/maestro/junit.xml \
  --no-ansi
MAESTRO_EXIT=$?
echo "Maestro 종료 코드: $MAESTRO_EXIT"

section "5) 증거 수집"
mkdir -p ci-artifacts
STAMP=$(date +%Y%m%d-%H%M%S)
adb exec-out screencap -p > "ci-artifacts/screen-$STAMP.png" 2>/dev/null \
  || echo "::warning::마지막 화면 스크린샷을 뜨지 못했다"
adb logcat -d -v threadtime > ci-artifacts/logcat.txt 2>/dev/null || true
adb logcat -d -b events -v threadtime > ci-artifacts/logcat-events.txt 2>/dev/null || true
adb shell dumpsys activity activities > ci-artifacts/dumpsys-activities.txt 2>/dev/null || true
adb shell dumpsys package "$PKG" > ci-artifacts/dumpsys-package.txt 2>/dev/null || true
# 오버레이가 실제로 창을 붙였는지 눈으로 볼 수 있는 근거(게이트는 아니고 참고용).
adb shell dumpsys window windows > ci-artifacts/dumpsys-window.txt 2>/dev/null || true
grep -F "JuqOverlay" ci-artifacts/logcat.txt > ci-artifacts/juq-overlay-log.txt 2>/dev/null || true
grep -F "$PKG" ci-artifacts/dumpsys-window.txt > ci-artifacts/windows-$PKG.txt 2>/dev/null || true
echo "--- 앱 프로세스 ---"
adb shell pidof "$PKG" || echo "(프로세스 없음)"
echo "--- 앱 창 후보 ---"
head -n 12 ci-artifacts/windows-$PKG.txt 2>/dev/null || true

section "6) 판정 — FATAL EXCEPTION / SIGSEGV / ANR 0건"
# 프로세스 이름은 로그에서 15자로 잘린다(예: com.app.juq → 그대로, 긴 이름은 잘림).
PKG_TRUNC=$(printf '%s' "$PKG" | cut -c1-15)

# FATAL EXCEPTION 블록마다 뒤 12줄에 'Process: <패키지>' 가 있어야 앱 귀속 크래시다.
grep -A 12 "FATAL EXCEPTION" ci-artifacts/logcat.txt > ci-artifacts/fatal-blocks.txt 2>/dev/null || true

FATAL_APP=$(count "Process: ${PKG}([,: ]|$)" ci-artifacts/fatal-blocks.txt)
FATAL_ALL=$(count "FATAL EXCEPTION" ci-artifacts/fatal-blocks.txt)
SIGNAL_APP=$(count "Fatal signal [0-9]+.*\(${PKG_TRUNC}" ci-artifacts/logcat.txt)
ANR_APP=$(count "ANR in ${PKG}([ :(]|$)" ci-artifacts/logcat.txt)
ANR_EVT=$(count "am_anr.*${PKG}" ci-artifacts/logcat-events.txt)

FAIL=0
[ "$MAESTRO_EXIT" -ne 0 ] && FAIL=1
[ "$FATAL_APP" -ne 0 ] && FAIL=1
[ "$SIGNAL_APP" -ne 0 ] && FAIL=1
[ "$ANR_APP" -ne 0 ] && FAIL=1
[ "$ANR_EVT" -ne 0 ] && FAIL=1

verdict() { if [ "$1" -eq 0 ]; then echo "PASS"; else echo "FAIL"; fi; }

{
  echo "### 3단계 에뮬레이터 스모크"
  echo ""
  echo "| 항목 | 값 | 판정 |"
  echo "|---|---:|---|"
  echo "| API 레벨 | ${API_LEVEL:-?} | — |"
  echo "| 러너 | ${RUNS_ON:-?} | — |"
  echo "| 패키지 | \`$PKG\` | — |"
  echo "| Maestro 종료 코드 | $MAESTRO_EXIT | $(verdict "$MAESTRO_EXIT") |"
  echo "| FATAL EXCEPTION (앱 귀속) | $FATAL_APP | $(verdict "$FATAL_APP") |"
  echo "| Fatal signal / SIGSEGV (앱) | $SIGNAL_APP | $(verdict "$SIGNAL_APP") |"
  echo "| ANR (main 버퍼) | $ANR_APP | $(verdict "$ANR_APP") |"
  echo "| ANR (events 버퍼) | $ANR_EVT | $(verdict "$ANR_EVT") |"
  echo ""
  echo "> 참고: 로그 전체의 FATAL EXCEPTION 블록 수는 $FATAL_ALL 개다(다른 프로세스 포함)."
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"

if [ "$FAIL" -ne 0 ]; then
  echo "::error::3단계 스모크 실패 — 위 표의 FAIL 항목을 확인해라"
  echo "--- 앱 귀속 FATAL 블록 ---"
  grep -B 2 -A 12 "Process: $PKG" ci-artifacts/fatal-blocks.txt 2>/dev/null || true
  echo "--- 앱 귀속 ANR ---"
  grep -E "ANR in $PKG|am_anr.*$PKG" ci-artifacts/logcat.txt ci-artifacts/logcat-events.txt 2>/dev/null || true
  exit 1
fi
echo "3단계 스모크 통과: Maestro PASS · FATAL 0 · SIGSEGV 0 · ANR 0"
