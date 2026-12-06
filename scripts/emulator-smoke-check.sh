#!/usr/bin/env bash
# ─────────────────────────────────────────────────────────────────────────────
# 360도(juq) 3단계 스모크의 실제 검사 본문 (v3.5.3)
#
#   호출: .github/workflows/emulator-smoke.yml 의 에뮬레이터 단계에서
#           script: bash scripts/emulator-smoke-check.sh
#         (ReactiveCircus/android-emulator-runner 는 `script` 를 **줄 단위**로 각각 다른
#          셸에서 실행한다. 그래서 변수·함수가 줄 사이에서 유지되지 않는다. 검사 로직을
#          이 파일 하나에 모아 두면 워크플로 쪽은 한 줄이면 충분하다.)
#
#   하는 일: APK 설치 → SYSTEM_ALERT_WINDOW 허용 → Maestro 스모크 → 통제된 재실행
#            → 증거 수집(dumpsys window / logcat) → 판정
#   판정 기준:
#     - Maestro 종료 코드 0
#     - 앱 귀속 FATAL EXCEPTION 0 · Fatal signal 0 · ANR 0
#     - **`ATTACH_OK`(원판 창 부착 성공) 로그가 1건 이상** — 이 앱의 목적은 오버레이다.
#       없으면 부착 시도/실패 로그(ATTACH_TRY · ATTACH_FAIL · ATTACH_ALL_FAILED)를 찍고 실패.
#
#   환경변수(워크플로가 넘긴다): GRANT_OVERLAY · MAESTRO_FLOW · INPUT_PACKAGE_NAME
# ─────────────────────────────────────────────────────────────────────────────
set -u

cd "${GITHUB_WORKSPACE:-.}"

APK="dist/app.apk"
FLOW="${MAESTRO_FLOW:-.maestro/maestro-smoke.yaml}"
ARTIFACTS="ci-artifacts"

section() { printf '\n=== %s ===\n' "$1"; }
count() { grep -c -E "$1" "$2" 2>/dev/null || true; }
verdict() { if [ "${1:-0}" -eq 0 ]; then echo "PASS"; else echo "FAIL"; fi; }

# 1) 패키지명 — 입력값 → dist/meta.env → APK badging 순서
PKG="${INPUT_PACKAGE_NAME:-}"
if [ -z "$PKG" ] && [ -f dist/meta.env ]; then
  # shellcheck disable=SC1091
  . ./dist/meta.env
  PKG="${PACKAGE_NAME:-}"
fi
if [ -z "$PKG" ] && [ -f "$APK" ]; then
  SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-/usr/local/lib/android/sdk}}"
  AAPT2="$(find "$SDK_ROOT/build-tools" -maxdepth 2 -name aapt2 -type f 2>/dev/null | sort -V | tail -n 1 || true)"
  if [ -n "$AAPT2" ]; then
    PKG="$("$AAPT2" dump badging "$APK" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1 || true)"
  fi
fi
if [ -z "$PKG" ]; then
  echo "::error::패키지명을 알 수 없다 (INPUT_PACKAGE_NAME · dist/meta.env · APK badging 모두 실패)"
  exit 1
fi
echo "패키지: $PKG · APK: $APK · 플로: $FLOW"

section "0) 기기 상태"
adb devices
adb shell getprop ro.build.version.sdk || true
adb shell getprop ro.product.cpu.abi || true

section "1) APK 설치 — $APK ($PKG)"
adb wait-for-device
if [ ! -f "$APK" ]; then
  echo "::error::$APK 가 없다 (앞 단계의 아티팩트 다운로드 확인)"
  exit 1
fi
adb install -r -t -g "$APK" || { echo "::error::APK 설치 실패"; exit 1; }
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
maestro --version || true
mkdir -p "$ARTIFACTS/maestro"
if [ -f "$FLOW" ]; then
  maestro test "$FLOW" \
    -e APP_ID="$PKG" \
    --test-output-dir "$ARTIFACTS/maestro" \
    --format JUNIT --output "$ARTIFACTS/maestro/junit.xml" \
    --no-ansi
  MAESTRO_EXIT=$?
else
  echo "::warning::Maestro 플로 파일이 없다: $FLOW — Maestro 단계는 건너뛴다"
  MAESTRO_EXIT=0
fi
echo "Maestro 종료 코드: $MAESTRO_EXIT"

section "4b) 통제된 실행 — 오버레이 부착 확인"
# Maestro 의 clearState(pm clear) 뒤에는 특수 권한(appops)이 초기화될 수 있다. 다시 허용한 뒤
# 앱을 한 번 더 띄운다. 이 실행이 \"오버레이가 정말 붙는가\"의 기준이다.
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
adb shell appops get "$PKG" SYSTEM_ALERT_WINDOW || true
adb shell am force-stop "$PKG" || true
sleep 1
adb shell monkey -p "$PKG" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 \
  || adb shell am start -n "$PKG/.MainActivity" >/dev/null 2>&1 || true
sleep 12
echo "--- 앱 프로세스 ---"
adb shell pidof "$PKG" || echo "(프로세스 없음)"
echo "--- 오버레이 창 후보 (dumpsys window) ---"
adb shell dumpsys window windows 2>/dev/null | grep -F "$PKG" | head -n 10 || true

section "5) 증거 수집"
mkdir -p "$ARTIFACTS"
STAMP=$(date +%Y%m%d-%H%M%S)
adb exec-out screencap -p > "$ARTIFACTS/screen-$STAMP.png" 2>/dev/null \
  || echo "::warning::마지막 화면 스크린샷을 뜨지 못했다"
adb logcat -d -v threadtime > "$ARTIFACTS/logcat.txt" 2>/dev/null || true
adb logcat -d -b events -v threadtime > "$ARTIFACTS/logcat-events.txt" 2>/dev/null || true
adb shell dumpsys activity activities > "$ARTIFACTS/dumpsys-activities.txt" 2>/dev/null || true
adb shell dumpsys package "$PKG" > "$ARTIFACTS/dumpsys-package.txt" 2>/dev/null || true
adb shell dumpsys window windows > "$ARTIFACTS/dumpsys-window.txt" 2>/dev/null || true
grep -F "JuqOverlay" "$ARTIFACTS/logcat.txt" > "$ARTIFACTS/juq-overlay-log.txt" 2>/dev/null || true

section "6) 판정 — 크래시 0건 + 오버레이 부착"
# 프로세스 이름은 로그에서 15자로 잘린다(예: com.app.juq → 그대로, 긴 이름은 잘림).
PKG_TRUNC=$(printf '%s' "$PKG" | cut -c1-15)

grep -A 12 "FATAL EXCEPTION" "$ARTIFACTS/logcat.txt" > "$ARTIFACTS/fatal-blocks.txt" 2>/dev/null || true

FATAL_APP=$(count "Process: ${PKG}([,: ]|$)" "$ARTIFACTS/fatal-blocks.txt")
FATAL_ALL=$(count "FATAL EXCEPTION" "$ARTIFACTS/fatal-blocks.txt")
SIGNAL_APP=$(count "Fatal signal [0-9]+.*\(${PKG_TRUNC}" "$ARTIFACTS/logcat.txt")
ANR_APP=$(count "ANR in ${PKG}([ :(]|$)" "$ARTIFACTS/logcat.txt")
ANR_EVT=$(count "am_anr.*${PKG}" "$ARTIFACTS/logcat-events.txt")

ATTACH_OK=$(count "ATTACH_OK" "$ARTIFACTS/juq-overlay-log.txt")
ATTACH_TRY=$(count "ATTACH_TRY" "$ARTIFACTS/juq-overlay-log.txt")
ATTACH_FAIL=$(count "ATTACH_FAIL|ATTACH_ALL_FAILED" "$ARTIFACTS/juq-overlay-log.txt")
OVERLAY_WINDOW=$(count "TYPE_APPLICATION_OVERLAY" "$ARTIFACTS/dumpsys-window.txt")

FATAL_APP=${FATAL_APP:-0}
FATAL_ALL=${FATAL_ALL:-0}
SIGNAL_APP=${SIGNAL_APP:-0}
ANR_APP=${ANR_APP:-0}
ANR_EVT=${ANR_EVT:-0}
ATTACH_OK=${ATTACH_OK:-0}
ATTACH_TRY=${ATTACH_TRY:-0}
ATTACH_FAIL=${ATTACH_FAIL:-0}
OVERLAY_WINDOW=${OVERLAY_WINDOW:-0}

FAIL=0
[ "$MAESTRO_EXIT" -ne 0 ] && FAIL=1
[ "$FATAL_APP" -ne 0 ] && FAIL=1
[ "$SIGNAL_APP" -ne 0 ] && FAIL=1
[ "$ANR_APP" -ne 0 ] && FAIL=1
[ "$ANR_EVT" -ne 0 ] && FAIL=1
[ "$ATTACH_OK" -eq 0 ] && FAIL=1

{
  echo "### 3단계 에뮬레이터 스모크"
  echo ""
  echo "| 항목 | 값 | 판정 |"
  echo "|---|---:|---|"
  echo "| 패키지 | \`$PKG\` | — |"
  echo "| Maestro 종료 코드 | $MAESTRO_EXIT | $(verdict "$MAESTRO_EXIT") |"
  echo "| FATAL EXCEPTION (앱 귀속) | $FATAL_APP | $(verdict "$FATAL_APP") |"
  echo "| Fatal signal / SIGSEGV (앱) | $SIGNAL_APP | $(verdict "$SIGNAL_APP") |"
  echo "| ANR (main 버퍼) | $ANR_APP | $(verdict "$ANR_APP") |"
  echo "| ANR (events 버퍼) | $ANR_EVT | $(verdict "$ANR_EVT") |"
  echo "| **오버레이 창 부착 성공(ATTACH_OK)** | $ATTACH_OK | $(verdict "$ATTACH_OK") |"
  echo "| 부착 시도 / 실패 로그 | $ATTACH_TRY / $ATTACH_FAIL | — |"
  echo "| TYPE_APPLICATION_OVERLAY 창 수 (dumpsys) | $OVERLAY_WINDOW | — |"
  echo ""
  echo "> 참고: 로그 전체의 FATAL EXCEPTION 블록 수는 $FATAL_ALL 개다(다른 프로세스 포함)."
} >> "${GITHUB_STEP_SUMMARY:-/dev/null}"

if [ "$FAIL" -ne 0 ]; then
  echo "::error::3단계 스모크 실패 — 위 표의 FAIL 항목을 확인해라"
  echo "--- 360도 오버레이 로그 (JuqOverlay) ---"
  tail -n 80 "$ARTIFACTS/juq-overlay-log.txt" 2>/dev/null || true
  echo "--- 앱 귀속 FATAL 블록 ---"
  grep -B 2 -A 12 "Process: $PKG" "$ARTIFACTS/fatal-blocks.txt" 2>/dev/null || true
  echo "--- 앱 귀속 ANR ---"
  grep -E "ANR in $PKG|am_anr.*$PKG" "$ARTIFACTS/logcat.txt" "$ARTIFACTS/logcat-events.txt" 2>/dev/null || true
  exit 1
fi

echo "3단계 스모크 통과: Maestro PASS · FATAL 0 · SIGSEGV 0 · ANR 0 · ATTACH_OK $ATTACH_OK"
