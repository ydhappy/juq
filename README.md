# Juq 360 — Android 각도기 오버레이

지도·사진 등 다른 앱 화면 위에 투명한 **0–360° 각도기**를 띄워 방위각을 재는 Android 앱입니다. 제작자 **yudami**.

- 앱을 열면 ‘다른 앱 위에 표시’ 권한을 확인해 **권한이 있으면 각도기를 즉시 자동으로 켜고**, 없으면 Android 설정 화면으로 **한 번 자동 이동**합니다. (거부하고 돌아와도 무한 반복하지 않고, 화면의 `권한` 버튼으로 다시 시도)
- 각도기 위를 터치할 때마다 **최대 3개**의 방위각을 색으로 구분해 함께 표시합니다. (1번 빨강 · 2번 파랑 · 3번 초록, 네 번째 터치부터 가장 오래된 각도부터 교체)
- 드래그하면 화면 절대좌표 기준으로 **흔들림 없이** 이동하고, 두 손가락으로 크기를 조절합니다.
- 플로팅 칩: `잠금`(터치를 지도로 통과) · `120°`(3섹터 가이드) · `지우기`(표시된 각도 1~3개 초기화) · `닫기`.

## 다운로드 (최신 릴리스 APK)

```
https://github.com/ydhappy/juq/releases/latest/download/juq-360-release.apk
```

검증된 릴리스(2026-12-04, run `47336155226`, 릴리스 `apk-18`): 49MB, `com.app.juq` versionCode 1 / versionName 1.0.0, minSdk 24 / targetSdk 36, `apksigner verify` 통과(V2 서명 `CN=Juq 360`, CI 키스토어). 이 APK의 JS 번들과 네이티브 오버레이(3개 각도·`clearAngles`)가 v2 코드로 빌드된 것을 확인했습니다.

## 설치와 사용

1. 위 링크에서 `juq-360-release.apk`를 내려받아 설치합니다. (Android 설정에서 ‘출처를 알 수 없는 앱’ 허용 필요)
2. 앱을 열면 권한이 없을 때 **다른 앱 위에 표시** 설정 화면으로 자동 이동합니다. Juq 360을 허용한 뒤 앱으로 돌아오면 각도기가 자동으로 켜집니다.
3. 네이버지도·카카오맵 등에서 각도기를 원하는 위치로 끌어 옮기고, 두 손가락으로 크기를 맞춥니다.
4. 각도기를 터치·롱프레스하면 중심 기준 방위각이 선으로 표시됩니다. 세 번까지 겹쳐 표시되고, 상단 배지에 `1) 45.2° NE 2) 165.0° SSE 3) 285.4° WNW`처럼 정리됩니다.
5. `지우기` 칩으로 표시된 각도를 한 번에 지우고, `잠금` 칩을 누르면 터치가 지도로 통과됩니다.

> 각도 기준: 화면 위쪽이 0°(N)이고 시계 방향으로 증가합니다. 오른쪽 90°(E) · 아래 180°(S) · 왼쪽 270°(W).

## 앱 화면

앱 안의 프리뷰 각도기에서도 동일하게 최대 3개의 각도를 표시합니다. 터치로 각도를 찍고, 상단 칩을 눌러 개별 삭제하거나 `지우기`로 모두 지울 수 있습니다. 길게 누르면 메모·사각형·원형 주석, 스냅 단위(1°·5°·10°), 캡처 저장, 오버레이 잠금, 시스템 오버레이 켜기/끄기 메뉴가 열립니다.

## 구조

| 경로 | 역할 |
| --- | --- |
| `app/(tabs)/index.tsx` | 앱 화면. 실행·포그라운드 복귀 시 권한 확인 후 오버레이 자동 시작, 3개 각도 표시, 제스처 |
| `components/protractor-overlay.tsx` | 프리뷰 각도기(SVG). 슬롯 3개(빨강·파랑·초록) 방위각 선 |
| `lib/native-overlay.ts` | 네이티브 오버레이 브리지 래퍼(웹·iOS·Expo Go에서는 안전하게 비활성) |
| `lib/protractor-math.ts` | 각도 계산·스냅·16방위 변환 |
| `plugins/with-android-overlay.js` | Expo Config Plugin. 권한·서비스·Kotlin 소스·릴리스 서명 설정 주입 |
| `plugins/android-overlay/kotlin/OverlayView.kt` | 투명 360° 각도기 렌더링, 최대 3개 방위각, raw 좌표 드래그·핀치 |
| `plugins/android-overlay/kotlin/OverlayService.kt` | 포그라운드 서비스. 각도기 창 + 플로팅 칩(잠금/120°/지우기/닫기) |
| `plugins/android-overlay/kotlin/OverlayModule.kt` | RN 브리지(`hasPermission`, `requestPermission`, `startOverlay`, `stopOverlay`, `isRunning`, `setLocked`, `setSectors`, `clearAngles`) |
| `docs/system-overlay-requirements.md` | Android 시스템 오버레이 요구사항과 구현 메모 |

## 개발

| 항목 | 명령 |
| --- | --- |
| 의존성 설치 | `pnpm install` |
| 개발 서버 | `pnpm dev` |
| 타입 검사 | `pnpm check` |
| 정적 검사 | `pnpm lint` |
| 단위 테스트 | `pnpm test` |
| 로컬 릴리스 APK | `pnpm apk:release` |

## Android APK 빌드 (GitHub Actions)

`main` 브랜치에 푸시하거나 Actions 탭에서 **Build Android APK**를 수동 실행하면 `ubuntu-latest`에서 릴리스 APK를 만들어 GitHub Release에 올립니다. **EAS·`EXPO_TOKEN`은 필요하지 않습니다.**

1. JDK 17 + Android SDK를 준비하고 `pnpm install --frozen-lockfile`을 실행합니다.
2. `npx expo prebuild --platform android --non-interactive`로 네이티브 프로젝트를 만들고, `plugins/with-android-overlay.js`가 오버레이 권한·서비스·Kotlin 소스·릴리스 서명을 넣습니다.
3. `keytool`로 릴리스 키를 만들고 `./gradlew assembleRelease`로 JS가 번들된 APK를 빌드한 뒤 `zipalign`·`apksigner`로 서명·검증합니다.
4. `juq-360-release.apk`를 워크플로 아티팩트와 GitHub Release에 게시합니다.

### 서명 키

- 워크플로는 실행마다 임시 릴리스 키를 새로 만듭니다. 그래서 이전 빌드 위에 덮어 설치하면 서명이 달라 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`이 날 수 있습니다. 기존 앱을 지우고 설치하거나, 키스토어를 Secret으로 고정하세요.
- 로컬 빌드용 키스토어는 `expo prebuild` 때 `android/app/juq-release.jks`로 자동 생성되며, 인증서 정보는 `CN=yudami, OU=Juq, O=yudami, L=Seoul, ST=Seoul, C=KR`, 별칭 `juq`, 기본 패스프레이즈 `juq360release`입니다(`JUQ_KEYSTORE_PASSWORD`·`JUQ_KEY_ALIAS`로 덮어쓸 수 있음).
- CI 키를 고정하려면: `keytool -genkeypair -keystore juq-release.jks -storetype PKCS12 -alias juq -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=yudami, OU=Juq, O=yudami, L=Seoul, ST=Seoul, C=KR"` → `base64 -w0 juq-release.jks` 값을 Secret `JUQ_KEYSTORE_BASE64`에, 비밀번호를 `JUQ_KEYSTORE_PASSWORD`에 넣고 워크플로의 키 생성 단계를 디코드 방식으로 바꿉니다.

### 빌드 트러블슈팅

- `android-actions/setup-android@v3`는 레거시 `tools` 패키지를 받으려다 실패합니다. `@v4`를 사용합니다.
- `assets`의 아이콘이 심볼릭 링크면 CI에서 `expo prebuild`가 `ENOENT`로 실패합니다. 실제 PNG를 커밋해야 합니다.
- `gradle.properties` 마지막 줄에 개행이 없을 수 있어, 빌드 스크립트에서 값을 덧붙일 때는 `printf '\n%s\n'`처럼 개행을 먼저 넣습니다.
- 미서명 APK는 Android가 설치를 거부하므로 워크플로는 항상 `apksigner verify`로 서명을 확인합니다.

## 라이선스

개인 프로젝트입니다. 제작자 yudami.
