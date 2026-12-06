#!/usr/bin/env bash
# 360도(juq) 2단계 — Android Lint 실행 + 게이트 판정.
#
# 왜 앱 모듈(:app)로 좁히나: 모듈 이름 없이 lintDebug 를 돌리면 node_modules 의 Gradle 프로젝트까지
# 같은 이름의 태스크를 찾아 실행한다(단위 테스트에서 같은 문제로 CI 가 실패했다).
#
# 왜 abortOnError 를 끄나: 이 저장소에는 자동테스트 도입 시점부터 있던 Lint Error 2건
# (OverlayTip/OverlayView 의 의도된 onDraw 직접 호출 = WrongCall)이 있다. Gradle 이 그 오류로 먼저
# 멈춰 버리면 "새로 생긴 오류"를 구분할 수 없다. 그래서 Gradle 은 끝까지 돌리고(abortOnError=false,
# scripts/prepare-android-unit-tests.sh 가 넣는다) **이 스크립트가** 판정한다:
#   - android-test/lint-known-issues.txt 에 적힌 기존 오류는 통과(이유가 적혀 있다)
#   - 목록에 없는 Error/Fatal 이 하나라도 있으면 실패
#   - 경고(Warning) 수는 요약에 남기되 게이트하지 않는다(기존 136건, 소음이 커서)
#
# 쓰는 곳:
#   CI   .github/workflows/ci-unit-lint.yml  — "Stage 2 — Android Lint"
#   로컬 bash scripts/run-android-lint.sh [android_dir]
#        LINT_RESULTS=<lint-results-debug.xml> bash scripts/run-android-lint.sh   # 판정만 다시
#
# 환경 변수:
#   LINT_TASK     기본 :app:lintDebug  (debug 변형이 없으면 :app:lint)
#   LINT_RESULTS  지정하면 Gradle 을 돌리지 않고 그 XML 만 판정한다
#   KNOWN_ISSUES  기본 android-test/lint-known-issues.txt
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
GRADLE_DIR="${1:-$ROOT/android}"
TASK="${LINT_TASK:-:app:lintDebug}"
KNOWN="${KNOWN_ISSUES:-$ROOT/android-test/lint-known-issues.txt}"
RESULTS="${LINT_RESULTS:-}"

if [ -z "$RESULTS" ]; then
  [ -e "$GRADLE_DIR/gradlew" ] || {
    echo "::error::$GRADLE_DIR 에 gradlew 가 없다. 먼저 'npx expo prebuild --platform android' 를 실행해라."
    exit 1
  }
  ( cd "$GRADLE_DIR" && chmod +x ./gradlew && echo "run-android-lint: $TASK ($GRADLE_DIR)" && ./gradlew "$TASK" --stacktrace --console=plain )
  RESULTS=$(find "$GRADLE_DIR" -path '*build/reports/lint-results-debug.xml' | head -n 1 || true)
  if [ -z "$RESULTS" ]; then
    RESULTS=$(find "$GRADLE_DIR" -path '*build/reports/lint-results-*.xml' | head -n 1 || true)
  fi
fi

if [ -z "$RESULTS" ] || [ ! -f "$RESULTS" ]; then
  echo "::error::Lint 결과 XML 을 찾지 못했다 — Lint 가 실제로 돌았는지 확인해라."
  exit 1
fi

echo "run-android-lint: 결과 $RESULTS"
python3 - "$RESULTS" "$KNOWN" <<'PY'
import os
import sys
import xml.etree.ElementTree as ET

results, known_path = sys.argv[1], sys.argv[2]

known = []
if os.path.exists(known_path):
    for line in open(known_path, encoding="utf-8"):
        line = line.split("#", 1)[0].strip()
        if not line:
            continue
        parts = line.split()
        if len(parts) < 2:
            continue
        known.append((parts[0], parts[1]))

root = ET.parse(results).getroot()
errors, warnings, hints, allowed, unexpected = [], 0, 0, [], []

for issue in root.findall("issue"):
    sev = issue.get("severity")
    if sev == "Warning":
        warnings += 1
        continue
    if sev == "Information":
        hints += 1
        continue
    if sev not in ("Error", "Fatal"):
        continue
    loc = issue.find("location")
    path = (loc.get("file") if loc is not None else "") or ""
    line = (loc.get("line") if loc is not None else "") or "?"
    entry = (issue.get("id"), path, line, issue.get("message") or "")
    errors.append(entry)
    if any(entry[0] == kid and kpath in path for kid, kpath in known):
        allowed.append(entry)
    else:
        unexpected.append(entry)

print(f"run-android-lint: Error/Fatal {len(errors)}건 (기존 허용 {len(allowed)} · 새 오류 {len(unexpected)}), Warning {warnings}건")

summary = os.environ.get("GITHUB_STEP_SUMMARY")
lines = [
    "### Lint",
    "",
    "| Error/Fatal | 기존 허용 | 새 오류 | Warning |",
    "|---:|---:|---:|---:|",
    f"| {len(errors)} | {len(allowed)} | {len(unexpected)} | {warnings} |",
]
if unexpected:
    lines += ["", "**새 오류**", ""]
    for iid, path, line, msg in unexpected:
        lines.append(f"- `{iid}` {path}:{line} — {msg}")
        print(f"::error file={path},line={line}::{iid}: {msg}")
elif errors:
    lines += ["", "기존 오류(허용 목록, android-test/lint-known-issues.txt):"]
    for iid, path, line, _ in allowed:
        lines.append(f"- `{iid}` {os.path.basename(path)}:{line}")
if summary:
    with open(summary, "a", encoding="utf-8") as fh:
        fh.write("\n".join(lines) + "\n")

if unexpected:
    print("run-android-lint: 새 Error/Fatal 이 있어 실패한다. 고치거나, 의도된 것이면 "
          "android-test/lint-known-issues.txt 에 이유와 함께 추가해라.")
    sys.exit(1)

print("run-android-lint: 통과")
PY
