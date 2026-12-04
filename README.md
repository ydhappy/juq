# 360도 — Android 각도기 오버레이

지도·사진 등 다른 앱 화면 위에 투명한 **0–360° 각도기**를 띄워 방위각을 재는 Android 앱입니다. 제작자 **yudami**.

앱을 열면 앱 화면 없이 **곧바로 오버레이만** 뜹니다. 각도기 위를 터치·드래그하면 선택된 번호의 각도가 그대로 따라오고, `1`·`2`·`3` 버튼으로 세 개의 각도를 따로 켜고 끌 수 있습니다.

## v3에서 달라진 점

| 항목 | v2 | v3 |
| --- | --- | --- |
| 앱 실행 | 앱 프리뷰 화면이 먼저 보임 | 권한이 있으면 **즉시 오버레이만** 표시(앱 화면은 뒤로), 없으면 **바로 권한 설정 화면** |
| 앱 화면 | 항상 표시 | **⚙️ 설정 화면만** (오버레이 메뉴바의 ⚙️로 열고, 닫으면 다시 오버레이만) |
| 120° 3섹터 가이드 | `120°` 버튼으로 켜고 끔 | **항상 켜짐** (`120°` 버튼 삭제) |
| 각도 슬롯 | 터치할 때마다 다음 슬롯에 자동 저장 | `1`·`2`·`3` 버튼으로 **켜기·선택·끄기**, 터치/드래그로 **활성 슬롯의 각도를 자유롭게 변경** |
| 메뉴바 | 고정 | **⋮⋮ 핸들 또는 `360도` 라벨**을 잡아 **화면 어디로든 이동** |
| 색·글자 | 고정 | 설정 화면에서 **통일 색상(팔레트 + HEX)** 과 **글자 크기(0.75x–1.60x)** 변경, 실행 중 즉시 반영 |

## v3.1에서 달라진 점

| 항목 | v3 | v3.1 |
| --- | --- | --- |
| 설정 화면 | 오버레이가 설정 화면 위에 그대로 떠 있음 | 설정 화면이 앞에 있으면 오버레이를 **즉시 화면에서 내림** (측정 각도는 유지) |
| 설정에서 복귀 | 즉시 반영 | **`오버레이로 돌아가기`·Android 뒤로가기** → 바뀐 색·글자 크기로 오버레이를 다시 띄우고 앱을 뒤로 보냄 |
| 메뉴바 이동 | `⋮⋮` 핸들·`360도` 라벨 | **메뉴바 전체(버튼 위 포함)** 어디를 잡고 끌어도 이동 (짧게 누르면 버튼 클릭 그대로) |
| `✕` (오버레이·설정 화면) | 오버레이만 종료 | **오버레이 종료 + 앱 태스크·최근 앱 목록에서 제거** (앱 완전 종료) |
| 핀치 확대·축소 | 창 좌표를 매 프레임 다시 계산해 흔들림 | 시작 시점의 두 손가락 거리와 **화면 절대 중점**만 사용 + 데드밴드/2px 임계값 → **흔들림 없이 부드럽게** |
| APK | minSdk 24, arm64+armeabi-v7a, R8 미적용 | **minSdk 33(Android 13+)**, **arm64-v8a 단일**, **R8 코드·리소스 축소 + `.so` 압축 저장** |

## v3.4에서 달라진 점

| 항목 | v3.3 | v3.4 |
| --- | --- | --- |
| 메뉴바 | 위쪽에 `360도` 이름 줄 + 버튼 줄 | **이름 줄 삭제** — 버튼 한 줄만 남은 컴펙트 바 |
| 각도 단위 | 1° | **5° 스냅**(355° 다음은 0°) — 드래그·터치 모두 5°에 딱 맞음 |
| 방위 표기 | `N · NE · E …` 영문 16방위 | **`북 · 북동 · 동 · 남동 · 남 · 남서 · 서 · 북서`** 한글 8방위 (예: `1) 120° 남동`) |
| 가운데 핀 | 불투명 허브 | **70% 투명(alpha 77)** — 지도 지명이 비쳐 보임 |
| `1` `2` `3` | 같은 번호를 한 번 더 누르면 끔 | **짧게: 선택·복원 / 길게: 끄기** — 끈 슬롯은 마지막 각도를 기억했다가 다시 켜면 그 자리로 복원 |
| 글자 크기 | 0.75x–1.60x(0.05 단위) | **1.00x–2.00x**(0.1 단위, 1.0·1.5·2.0 프리셋) |
| 사용 팁 체크박스 | 켜면 저장, 끄면 저장 안 됨 | **체크 상태 그대로 저장**(켜면 다음부터 안 봄 · 끄면 다음에 다시 봄), 행 전체가 48dp 터치 영역 |
| 저장 | 없음(앱을 끄면 각도 초기화) | **✕ 종료·서비스 종료 시 핀 상태 저장** — 번호별 켜짐/꺼짐·마지막 각도·활성 번호·각도기 크기·위치가 다음 실행에 그대로 복원 |

## 다운로드 (최신 릴리스 APK)

```
https://github.com/ydhappy/juq/releases/latest/download/angle360.apk
```

CI가 만드는 원본 자산 이름은 `juq-360-release.apk`이고, 같은 릴리스에 `angle360.apk` 이름으로도 올려 두어 위 고정 링크로 받을 수 있습니다. (`angle360.apk`가 아직 없다면 `https://github.com/ydhappy/juq/releases/latest/download/juq-360-release.apk`를 사용하세요.)

검증된 릴리스(2026-12-04, run `47354806216`, 릴리스 `apk-21`, 커밋 `d3c0484`): 두 자산 모두 **23,768,878 bytes(22.7MB)**, sha256 `b1ffbb7fb8bde39f0ecfc72f902af10e6737c167feaed1cf8841b42fde060ed8`, `com.app.juq` versionCode 1 / versionName 1.0.0, **minSdk 33 / targetSdk 36**, `apksigner` V2 서명 `CN=Juq 360`. APK 안에서 `lib/arm64-v8a`만 있고 `.so` 22개가 모두 deflate 압축, dex가 10.79MB(R8 적용, `:app:minifyReleaseWithR8` 로그 확인), `com.app.juq.overlay.OverlayModule`·`OverlayService`·`MainActivity` 등 keep 규칙 대상 클래스가 남아 있고, JS 번들에 `360도 설정`·`앱 종료`·`pauseOverlay`·`exitApp`이 포함된 것을 확인했습니다.

이전 릴리스(2026-12-04, run `47349205552`, 릴리스 `apk-20`, v3): 50,660,857 bytes(49MB), minSdk 24 / targetSdk 36 — v3.1에서 **용량 53% 감소**.

## 설치와 사용

1. 위 링크에서 `angle360.apk`를 내려받아 설치합니다. (Android 설정에서 ‘출처를 알 수 없는 앱’ 허용 필요)
2. 앱을 엽니다.
   - **‘다른 앱 위에 표시’ 권한이 없으면** Android 설정 화면이 바로 열립니다. 360도를 허용하고 뒤로 가면 각도기가 자동으로 켜집니다.
   - **권한이 있으면** 앱 화면 없이 곧바로 오버레이가 뜹니다.
3. 네이버지도·카카오맵 위에서 각도기를 원하는 위치로 옮깁니다.
   - 각도기 **가운데 허브**를 끌면 각도기가 이동합니다.
   - 두 손가락으로 **확대·축소**(핀치)하고, 두 손가락으로 끌면 함께 이동합니다.
   - 오버레이 메뉴바의 **어느 곳(버튼 위 포함)** 을 잡고 끌어도 메뉴바가 움직이고, 짧게 누르면 그 버튼이 그대로 눌립니다.
4. **각도 재기**: 각도기 위를 터치하거나 드래그하면 현재 활성 슬롯의 각도가 **5° 단위로** 바뀝니다.
5. **`1` `2` `3` 버튼**
   - 꺼져 있는 번호를 **짧게** 누르면 그 슬롯이 **켜지고 활성 슬롯**이 됩니다. 이전에 그 번호로 맞춰 둔 각도가 있으면 **그 각도 그대로 다시 나타납니다**(처음 켜는 번호는 0°).
   - 켜져 있는 다른 번호를 짧게 누르면 **그 번호로 활성 슬롯만 전환**됩니다(각도 유지).
   - 켜져 있는 번호를 **길게** 누르면 **그 핀이 숨겨집니다.** 마지막 각도는 기억되므로 다시 짧게 누르면 그 자리로 돌아옵니다.
   - **`지우기`** 는 기억된 각도까지 포함한 전체 초기화입니다.
6. **`지우기`**: 1·2·3 각도와 기억된 각도를 모두 초기화합니다.
7. **`잠금`**: 오버레이가 터치를 통과시켜 지도를 자유롭게 조작할 수 있습니다. 다시 누르면 측정 모드로 돌아옵니다.
8. **`⚙️`**: 설정 화면을 엽니다. **`✕`** 는 오버레이를 끄고 앱을 **완전히 종료**합니다(최근 앱 목록에서도 사라집니다). 돌아가려면 `⚙️` 설정 화면의 **`오버레이로 돌아가기`** 를 누르세요.
9. **저장**: `✕` 로 끄거나 서비스를 종료하면 1·2·3 핀 상태(켜짐/꺼짐·각도·활성 번호)와 각도기 크기·위치가 저장됩니다. 앱을 다시 열면 **그 상태 그대로** 이어집니다.

> 각도 기준: 화면 위쪽이 0°(북)이고 시계 방향으로 증가합니다. 오른쪽 90°(동) · 아래 180°(남) · 왼쪽 270°(서).

## 설정 화면

- **숫자 · 원 · 눈금 · 선 색상**: 흰색·검정·네이비·빨강·주황·노랑·초록·시안·파랑·보라 팔레트와 `#RRGGBB` 직접 입력. 120° 가이드선·원·눈금·숫자·각도선이 모두 이 색으로 통일됩니다.
- **글자 크기**: `−` / `+`(0.1 단위)와 1.0x·1.5x·2.0x 프리셋.
- 설정은 누르는 즉시 `SharedPreferences`(`juq_overlay_settings`)에 저장됩니다.
- 설정 화면이 앞에 있는 동안 오버레이는 화면에서 내려가 있어 **설정 화면을 가리지 않습니다**. 서비스와 측정 각도는 그대로 남습니다.
- **오버레이로 돌아가기** / Android **뒤로가기**: 바뀐 색·글자 크기로 오버레이를 **즉시 다시 띄우고** 앱을 뒤로 보냅니다.
- **`✕`**: 오버레이를 끄고 앱을 **완전히 종료**합니다(태스크·최근 앱 목록에서 제거).

## 구조

| 경로 | 역할 |
| --- | --- |
| `app/(tabs)/index.tsx` | 앱 프리뷰(권한이 없을 때의 대체 화면). 3개 슬롯 미리보기·주석·캡처, 우상단 ⚙️로 설정 이동 |
| `app/settings.tsx` | 설정 화면. 통일 색상 팔레트·HEX 입력·글자 크기·미리보기 |
| `app/_layout.tsx` | 실행 모드(`settings`/`overlay`)에 따라 설정 화면으로 라우팅 |
| `components/protractor-overlay.tsx` | 프리뷰 각도기(SVG) |
| `lib/native-overlay.ts` | 네이티브 브리지 래퍼(웹·iOS·Expo Go에서는 안전하게 비활성) |
| `lib/protractor-math.ts` | 각도 계산·스냅·한글 8방위 변환 |
| `plugins/with-android-overlay.js` | Expo Config Plugin. 권한·서비스·Kotlin 소스·`MainActivity` 실행 동작·릴리스 서명·`.so` 압축(packagingOptions) 주입 |
| `plugins/android-overlay/kotlin/OverlayPrefs.kt` | 오버레이 설정(색·글자 크기)과 **마지막 핀 상태·창 위치/크기** SharedPreferences |
| `plugins/android-overlay/kotlin/OverlayView.kt` | 투명 360° 각도기 렌더링, 3슬롯 각도, 통일 색상·글자 크기, 허브 드래그·핀치 |
| `plugins/android-overlay/kotlin/OverlayService.kt` | 포그라운드 서비스. 각도기 창 + 플로팅 메뉴바(`⋮⋮` `1` `2` `3` `지우기` `잠금` `⚙️` `✕`). 메뉴바 전체 드래그, 설정 화면 동안 창 숨김(`ACTION_SUSPEND`), `✕` = 앱 종료 |
| `plugins/android-overlay/kotlin/OverlayModule.kt` | RN 브리지(`hasPermission`, `requestPermission`, `startOverlay`, `pauseOverlay`, `stopOverlay`, `exitApp`, `isRunning`, `setLocked`, `clearAngles`, `getSettings`, `setSettings`, `moveTaskToBack`, `consumeLaunchMode`) |
| `docs/system-overlay-requirements.md` | Android 시스템 오버레이 요구사항과 구현 메모 |

### 실행 흐름 (네이티브)

`plugins/with-android-overlay.js`가 `expo prebuild` 때 생성된 `MainActivity.kt`에 `onResume`/`onNewIntent` 로직을 넣습니다.

1. 오버레이의 **⚙️** → `OverlayModule.requestSettingsScreen()` 플래그를 세우고, **오버레이 창을 즉시 내린 뒤**(`ACTION_SUSPEND`) 런처 인텐트로 앱 태스크를 앞으로 가져옵니다.
2. `MainActivity`가 그 요청을 한 번만 소비해 **설정 화면**을 보여줍니다(이때는 앱을 뒤로 보내지 않음).
3. 그 외의 실행·복귀에서는 권한이 있으면 **오버레이 서비스를 켜고 `moveTaskToBack(true)`** 로 앱 화면을 감춥니다. 설정 화면에서 홈/최근 앱으로 나갔다가 앱 아이콘을 다시 누르면(`onUserLeaveHint`) 설정 상태를 끝내고 **오버레이가 정상적으로 다시 뜹니다**.
4. 권한이 없으면 Android의 ‘다른 앱 위에 표시’ 설정 화면을 **프로세스당 1회** 엽니다.

## 개발

| 항목 | 명령 |
| --- | --- |
| 의존성 설치 | `pnpm install` |
| 개발 서버 | `pnpm dev` |
| 타입 검사 | `pnpm check` |
| 정적 검사 | `pnpm lint` |
| 단위 테스트 | `pnpm test` |
| 로컬 릴리스 APK | `pnpm apk:release` → `angle360.apk` |

## Android APK 빌드 (GitHub Actions)

`main` 브랜치에 푸시하거나 Actions 탭에서 **Build Android APK**를 수동 실행하면 `ubuntu-latest`에서 릴리스 APK를 만들어 GitHub Release에 올립니다. **EAS·`EXPO_TOKEN`은 필요하지 않습니다.**

1. JDK 17 + Android SDK를 준비하고 `pnpm install --frozen-lockfile`을 실행합니다.
2. `npx expo prebuild --platform android --non-interactive`로 네이티브 프로젝트를 만들고, `plugins/with-android-overlay.js`가 오버레이 권한·서비스·Kotlin 소스·`MainActivity` 실행 동작·릴리스 서명을 넣습니다.
3. `keytool`로 릴리스 키를 만들고 `./gradlew assembleRelease`로 JS가 번들된 APK를 빌드한 뒤 `zipalign`·`apksigner`로 서명·검증합니다.
4. APK를 워크플로 아티팩트와 GitHub Release(`apk-<run_number>` 태그)에 게시합니다.

### APK 크기 (Android 13+ · arm64 전용 · R8)

`app.config.ts`의 `expo-build-properties`에서 다음을 지정합니다. Play 스토어가 아니라 APK를 직접 설치하는 앱이라 필요한 부분만 광범위하게 덜어냄​니다.

| 설정 | 값 | 효과 |
| --- | --- | --- |
| `minSdkVersion` | `33` | Android 13(API 33) 이상만 지원(구버전 호환 코드·리소스 제거) |
| `buildArchs` | `["arm64-v8a"]` | 32비트 `armeabi-v7a` 네이티브 라이브러리 제외 |
| `enableMinifyInReleaseBuilds` | `true` | R8 코드 축소·난독화 |
| `enableShrinkResourcesInReleaseBuilds` | `true` | 사용하지 않는 리소스 제거 |
| `useLegacyPackaging` | `true` | `.so`를 APK 안에서 압축 저장(`packagingOptions.jniLibs.useLegacyPackaging`) |
| `extraProguardRules` | `-keep class com.app.juq.** { *; }` 등 | R8이 리플렉션으로 호출되는 RN 브리지·오버레이를 지우지 않게 유지 |

`plugins/with-android-overlay.js`도 `android/app/build.gradle`의 `android {}`에 `packagingOptions { jniLibs { useLegacyPackaging true } }`를 한 번만 넣어 `.so` 압축을 보장합니다. 32비트 기기와 x86 에뮬레이터에서는 설치되지 않습니다.

### APK 파일 이름 (`angle360.apk`)

- 저장소의 `package.json`·README·로컬 빌드는 **`angle360.apk`** 를 사용합니다.
- CI 워크플로는 아직 `juq-360-release.apk`로 게시합니다. 워크플로의 파일 이름을 `angle360.apk`로 바꾸려면 `.github/workflows/android-apk.yml`의 아래 두 곳만 수정하면 됩니다(저장소 `workflows` 권한이 있는 계정으로 직접 수정해야 합니다).
  - **21번째 줄** `env:` 블록: `APK_NAME: juq-360-release.apk` → `APK_NAME: angle360.apk`
  - **185번째 줄** 릴리스 본문의 다운로드 문구(선택)
- 그 전까지는 빌드가 끝난 뒤 같은 릴리스에 `angle360.apk` 이름으로 자산을 한 번 더 올려 `releases/latest/download/angle360.apk` 고정 링크를 유지합니다.

### 서명 키 (업데이트 설치)

- 현재 워크플로는 **실행마다 임시 릴리스 키를 새로 만듭니다**. 그래서 이전 빌드 위에 덮어 설치하면 서명이 달라 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`이 납니다. 앱을 지우고 설치하거나, 아래처럼 키를 고정해야 매번 지우지 않고 업데이트할 수 있습니다.
- **현재 워크플로가 지원하는 Secret은 `JUQ_KEYSTORE_PASSWORD` 하나뿐입니다.** `JUQ_KEYSTORE_BASE64`를 읽는 단계는 없습니다. 키를 고정하려면 ① 고정 키스토어를 만들어 Secret에 넣고 ② 워크플로의 “Create release signing keystore” 단계를 디코드 방식으로 바꿔야 합니다(②는 `workflows` 권한 필요).

```bash
# ① 고정 키스토어 만들기 (한 번만, 이 파일을 잃어버리면 이후 업데이트 불가)
keytool -genkeypair -keystore juq-release.jks -storetype PKCS12 -alias juq \
  -keyalg RSA -keysize 2048 -validity 10000 \
  -dname "CN=Juq 360, OU=Juq, O=Juq, L=Seoul, ST=Seoul, C=KR"
base64 -w0 juq-release.jks   # → GitHub Secret JUQ_KEYSTORE_BASE64
# 비밀번호 → GitHub Secret JUQ_KEYSTORE_PASSWORD
```

```yaml
# ② .github/workflows/android-apk.yml 의 "Create release signing keystore" 단계 교체
- name: Create release signing keystore
  env:
    KEYSTORE_BASE64: ${{ secrets.JUQ_KEYSTORE_BASE64 }}
  run: |
    set -euo pipefail
    if [ -n "${KEYSTORE_BASE64:-}" ]; then
      echo "$KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/juq-release.jks"
    else
      PASS="${KEYSTORE_PASSWORD:-juq360release}"
      keytool -genkeypair -v -keystore "$RUNNER_TEMP/juq-release.jks" \
        -storetype PKCS12 -alias juq -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$PASS" -keypass "$PASS" \
        -dname "CN=Juq 360, OU=Juq, O=Juq, L=Seoul, ST=Seoul, C=KR"
    fi
```

> 인증서 주체(CN)는 워크플로의 `apksigner verify | grep "CN=Juq 360"` 검사와 맞춰야 하므로 위 `-dname`을 그대로 쓰는 것이 안전합니다.

- 로컬 빌드용 키스토어는 `expo prebuild` 때 `android/app/juq-release.jks`로 자동 생성되며(`CN=yudami`, 별칭 `juq`, 기본 패스프레이즈 `juq360release`, `JUQ_KEYSTORE_PASSWORD`·`JUQ_KEY_ALIAS`로 덮어쓰기 가능) CI 키와는 별개입니다.

### 빌드 트러블슈팅

- `android-actions/setup-android@v3`는 레거시 `tools` 패키지를 받으려다 실패합니다. `@v4`를 사용합니다.
- `assets`의 아이콘이 심볼릭 링크면 CI에서 `expo prebuild`가 `ENOENT`로 실패합니다. 실제 PNG를 커밋해야 합니다.
- `gradle.properties` 마지막 줄에 개행이 없을 수 있어, 빌드 스크립트에서 값을 덧붙일 때는 `printf '\n%s\n'`처럼 개행을 먼저 넣습니다.
- 미서명 APK는 Android가 설치를 거부하므로 워크플로는 항상 `apksigner verify`로 서명을 확인합니다.

## 라이선스

MIT
