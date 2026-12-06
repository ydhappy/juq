#!/usr/bin/env bash
# 360도(juq) 1단계 — Robolectric JVM 단위 테스트 실행.
#
# `./gradlew testDebugUnitTest` 를 모듈 이름 없이 돌리면 node_modules 안의 Gradle 프로젝트
# (예: :expo-modules-core)까지 같은 태스크를 찾아 실행한다. 그 모듈에는 smoke 테스트가 없어
# `--tests 'smoke.*'` 필터가 "No tests found" 로 실패한다. 그래서 앱 모듈(:app)로 범위를 좁힌다.
#
# 쓰는 곳:
#   CI   .github/workflows/ci-unit-lint.yml  — "Stage 1 — Robolectric JVM unit tests"
#   로컬 bash scripts/run-android-unit-tests.sh            (android/ 가 이미 있을 때)
#
# 환경 변수로 덮어쓸 수 있다:
#   UNIT_TEST_TASK   기본 :app:testDebugUnitTest   (라이브러리 모듈만 있으면 test)
#   SMOKE_TEST_FILTER 기본 smoke.*                 (테스트 패키지 이름)
#   EXPECT_SMOKE_TESTS 기본 true                   (false 면 결과 XML 확인을 건너뜀)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLE_DIR="${1:-$ROOT/android}"
TASK="${UNIT_TEST_TASK:-:app:testDebugUnitTest}"
FILTER="${SMOKE_TEST_FILTER:-smoke.*}"
EXPECT="${EXPECT_SMOKE_TESTS:-true}"

[ -x "$GRADLE_DIR/gradlew" ] || [ -f "$GRADLE_DIR/gradlew" ] || {
  echo "::error::$GRADLE_DIR 에 gradlew 가 없다. 먼저 'npx expo prebuild --platform android' 를 실행해라."
  exit 1
}

cd "$GRADLE_DIR"
chmod +x ./gradlew

echo "run-android-unit-tests: $TASK --tests '$FILTER' ($GRADLE_DIR)"
./gradlew "$TASK" --tests "$FILTER" --stacktrace --console=plain

if [ "$EXPECT" = "true" ]; then
  # 초록불이어도 테스트가 0건이면 의미가 없다 — 결과 XML 로 실제 실행을 확인한다.
  found=$(find . -path '*build/test-results/*' -name 'TEST-smoke*.xml' | wc -l)
  if [ "$found" -eq 0 ]; then
    echo "::error::smoke 테스트 결과 XML 이 없다 — 테스트가 실제로 돌지 않았다(scripts/prepare-android-unit-tests.sh 확인)."
    exit 1
  fi
  echo "run-android-unit-tests: 결과 XML $found 개"
  # 건너뜀만 있고 실행된 테스트가 없는 경우도 알린다(거짓 통과 방지).
  if grep -q 'tests="0"' $(find . -path '*build/test-results/*' -name 'TEST-smoke*.xml') 2>/dev/null; then
    echo "::warning::테스트 0건으로 기록된 결과가 있다 — 건너뛴 항목이 아닌지 확인해라."
  fi
fi

echo "run-android-unit-tests: 통과"
