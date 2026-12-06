#!/usr/bin/env bash
# 360도(juq) 1단계 자동테스트 준비 — Expo prebuild 가 만든 android/ 에 Robolectric 테스트를 붙인다.
#
# 이 저장소는 `android/` 를 커밋하지 않는다(.gitignore). `expo prebuild` 는 매번 그 폴더를 새로
# 만들기 때문에 Gradle 테스트 설정(testOptions·testImplementation)과 테스트 소스를 그 안에 둘 수
# 없다. 그래서 아래 둘을 prebuild **직후** 이 스크립트로 넣는다.
#
#   1. android/app/src/test/kotlin/smoke/RobolectricSmokeTest.kt  ← android-test/smoke/ 에서 복사
#   2. android/app/build.gradle 뒤에 Robolectric 설정 블록 추가(마커가 있으면 다시 넣지 않는다)
#
# 쓰는 곳:
#   CI   .github/workflows/ci-unit-lint.yml  — prebuild 다음 스텝
#   로컬 bash scripts/prepare-android-unit-tests.sh
#        cd android && ./gradlew testDebugUnitTest --tests 'smoke.*'
#
# 앱 코드·매니페스트·워크플로는 건드리지 않는다. 실패하면 조용히 넘어가지 않고 0 이 아닌 코드로 끝난다.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ANDROID_DIR="${1:-$ROOT/android}"

SOURCE="$ROOT/android-test/smoke/RobolectricSmokeTest.kt"
GRADLE_FILE="$ANDROID_DIR/app/build.gradle"
TEST_DIR="$ANDROID_DIR/app/src/test/kotlin/smoke"
MARKER="juq android unit tests"

fail() {
  echo "::error::$*" >&2
  echo "prepare-android-unit-tests: $*" >&2
  exit 1
}

[ -f "$SOURCE" ] || fail "테스트 소스가 없다: $SOURCE"
[ -d "$ANDROID_DIR/app" ] || fail "android/ 가 없다. 먼저 'npx expo prebuild --platform android' 를 실행해라: $ANDROID_DIR"
[ -f "$GRADLE_FILE" ] || fail "android/app/build.gradle 이 없다: $GRADLE_FILE"

if grep -q 'JUQ_KEYSTORE_PATH' "$GRADLE_FILE"; then
  echo "prepare-android-unit-tests: with-android-overlay 플러그인이 적용된 build.gradle 확인"
else
  echo "::warning::build.gradle 에 오버레이 플러그인의 릴리스 서명 블록이 없다 — prebuild 가 플러그인을 건너뛰었는지 확인해라"
fi

# ─이 설정 블록은 android/app/build.gradle 끝에 붙는다. Groovy DSL 에서 android{}/dependencies{} 를
# 두 번 써도 같은 확장을 설정하는 것이라 문제가 없다.
if grep -q "$MARKER" "$GRADLE_FILE"; then
  echo "prepare-android-unit-tests: Gradle 설정은 이미 들어 있다(건너뜀)"
else
  cat >> "$GRADLE_FILE" <<'GRADLE'

// ── juq android unit tests — 1단계 Robolectric (templates/android-testing) ────────────────
// Expo prebuild 는 android/ 를 매번 새로 만들기 때문에 이 설정을 저장소에 둘 수 없다.
// scripts/prepare-android-unit-tests.sh 가 prebuild 직후 이 블록을 붙인다.
// 이 마커 줄을 지우지 말 것: 마커가 보이면 스크립트가 다시 붙이지 않는다.
android {
    testOptions {
        unitTests {
            // 없으면 Robolectric 이 매니페스트·리소스를 못 찾아 모든 테스트가 실패한다.
            includeAndroidResources = true
            // android.jar 스텁 메서드가 예외 대신 기본값을 돌려주게 한다(계측 없는 JVM 테스트용).
            returnDefaultValues = true
        }
    }

    lint {
        // 이 저장소에는 자동테스트 도입 시점부터 있던 Lint Error 2건(의도된 onDraw 직접 호출)이 있다.
        // Gradle 이 그것으로 먼저 멈추면 "새로 생긴 오류"를 구분할 수 없으므로 여기서는 멈추지 않고,
        // 판정은 scripts/run-android-lint.sh 가 android-test/lint-known-issues.txt 와 비교해 한다.
        abortOnError = false
    }
}

dependencies {
    testImplementation "junit:junit:4.13.2"
    testImplementation "org.robolectric:robolectric:4.18.1"
    testImplementation "androidx.test:core:1.7.0"
}
GRADLE
  echo "prepare-android-unit-tests: Gradle 설정 추가 (testOptions + Robolectric 의존성)"
fi

mkdir -p "$TEST_DIR"
cp "$SOURCE" "$TEST_DIR/RobolectricSmokeTest.kt"
echo "prepare-android-unit-tests: 테스트 소스 복사 → ${TEST_DIR#"$ROOT"/}/RobolectricSmokeTest.kt"

echo "prepare-android-unit-tests: 준비 완료 — 'cd android && ./gradlew testDebugUnitTest --tests smoke.*'"
