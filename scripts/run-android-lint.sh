#!/usr/bin/env bash
# 360도(juq) 2단계 — Android Lint 실행.
#
# 단위 테스트와 같은 이유로 앱 모듈(:app)로 범위를 좁힌다. 모듈 이름 없이 lintDebug 를 돌리면
# node_modules 의 Gradle 프로젝트까지 같은 이름의 태스크를 찾아 실행한다.
#
# 쓰는 곳:
#   CI   .github/workflows/ci-unit-lint.yml  — "Stage 2 — Android Lint"
#   로컬 bash scripts/run-android-lint.sh
#
# 환경 변수:
#   LINT_TASK   기본 :app:lintDebug   (debug 변형이 없으면 :app:lint)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLE_DIR="${1:-$ROOT/android}"
TASK="${LINT_TASK:-:app:lintDebug}"

[ -e "$GRADLE_DIR/gradlew" ] || {
  echo "::error::$GRADLE_DIR 에 gradlew 가 없다. 먼저 'npx expo prebuild --platform android' 를 실행해라."
  exit 1
}

cd "$GRADLE_DIR"
chmod +x ./gradlew

echo "run-android-lint: $TASK ($GRADLE_DIR)"
./gradlew "$TASK" --stacktrace --console=plain

echo "run-android-lint: 통과"
