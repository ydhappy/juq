# juq

ChatGPT/Codex와 GitHub를 연동하여 프로젝트를 개발·검토·관리하기 위한 작업 저장소입니다.

## 기본 운영 방식

- 기본 브랜치: `main`
- 기능 개발 및 수정: 별도 브랜치에서 작업
- 변경 사항: Pull Request로 검토 후 병합
- 비밀키, 토큰, 비밀번호, 개인정보는 커밋하지 않음

## 연동 상태

- GitHub 계정: `ydhappy`
- 저장소: `ydhappy/juq`
- 읽기·쓰기·관리자 권한 확인 완료
- ChatGPT GitHub 커넥터 연결 확인 완료

## Juq 360 앱

Juq는 투명한 0~360도 각도기 오버레이, 짧은 터치 방향 측정, 드래그 이동, 핀치 확대·축소, 긴 터치 메모·도형 메뉴와 캡처 저장 기능을 제공하는 Expo 기반 모바일 앱입니다.

| 항목 | 실행 방법 |
| --- | --- |
| 개발 서버 | `pnpm dev` |
| 단위 테스트 | `pnpm test` |
| 타입 검사 | `pnpm check` |
| 정적 검사 | `pnpm lint` |
| APK 빌드 | `pnpm apk:build` |

## Android APK 빌드 (GitHub Actions)

`main` 브랜치에 푸시하거나 Actions 탭에서 **Build Android APK** 워크플로를 수동 실행하면 GitHub Actions 러너에서 직접 APK를 빌드합니다. **EAS·`EXPO_TOKEN`은 필요하지 않습니다.**

1. `actions/setup-java@v4`(JDK 17)와 `android-actions/setup-android@v3`로 빌드 환경을 준비합니다.
2. `pnpm install --frozen-lockfile` 후 `npx expo prebuild --platform android --non-interactive`로 네이티브 프로젝트를 생성합니다. 이때 `plugins/with-android-overlay.js`가 오버레이 권한·서비스·Kotlin 소스를 자동으로 넣습니다.
3. `./gradlew assembleRelease`로 JS가 번들된 릴리스 APK를 만들고, CI에서 `keytool`로 만든 릴리스 키로 `zipalign` + `apksigner` 서명을 합니다. (`secrets.JUQ_KEYSTORE_PASSWORD`가 있으면 그 값을, 없으면 기본 패스프레이즈를 사용합니다.)
4. 서명된 `juq-360-release.apk`를 워크플로 아티팩트와 **GitHub Release**에 함께 업로드합니다.

최신 APK 고정 다운로드 링크:

```
https://github.com/ydhappy/juq/releases/latest/download/juq-360-release.apk
```

검증된 릴리스(2026-12-04, run 47332133235): `https://github.com/ydhappy/juq/releases/download/apk-17/juq-360-release.apk` (49MB, `com.app.juq`, minSdk 24 / targetSdk 36, V2 서명 `CN=Juq 360`)

### 서명 키 주의사항

현재 워크플로는 실행마다 `keytool`로 **새 릴리스 키를 생성**합니다. 따라서 이전 빌드 위에 업데이트 설치하면 서명이 달라 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`이 날 수 있습니다. 업데이트 설치를 유지하려면 키스토어를 비밀로 보관하세요.

1. 로컬에서 키스토어를 한 번 만듭니다. (예: `keytool -genkeypair -keystore juq-release.jks -storetype PKCS12 -alias juq -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Juq 360, O=Juq, C=KR"`)
2. `base64 -w0 juq-release.jks` 결과를 저장소 Secret `JUQ_KEYSTORE_BASE64`에, 키 비밀번호를 `JUQ_KEYSTORE_PASSWORD`에 넣습니다.
3. 워크플로의 키 생성 단계를 `JUQ_KEYSTORE_BASE64`를 디코드하는 방식으로 바꾸면 이후 빌드가 같은 키로 서명됩니다.

### 기기 설치와 사용

1. APK를 내려받아 설치합니다. (Android 설정에서 ‘출처를 알 수 없는 앱’ 허용 필요)
2. 앱의 `다른 앱 위 오버레이`에서 **권한**을 눌러 Android 설정의 **다른 앱 위에 표시**를 허용합니다.
3. **켜기**를 누르면 네이버지도·카카오맵 등 다른 앱 위에 360° 각도기가 뜹니다.
4. 플로팅 칩: `잠금`(터치를 지도로 통과) · `120°`(3섹터 가이드) · `닫기`.
5. 각도기 위를 짧게 터치하거나 길게 누르면 중심 기준 방위각과 빨간 방향선이 표시되고, 드래그하면 이동, 두 손가락으로 확대·축소합니다.

> 미서명 APK는 Android에서 설치가 거부되므로 워크플로는 항상 릴리스 키로 서명한 뒤 `apksigner verify`로 검증합니다.

### CI 트러블슈팅 기록

- `android-actions/setup-android@v3`는 구글가 내린 레거시 `tools` 패키지를 설치하려다 실패합니다. `@v4`를 사용하세요.
- `Assets`의 아이콘이 심볼릭 링크면 CI에서 대상 파일이 없어 `expo prebuild`가 `ENOENT`로 실패합니다. 실제 PNG를 커밋해야 합니다.
- `gradle.properties`는 마지막 줄 개행이 없을 수 있어, 빌드 스크립트에서 값을 덧붙일 때는 `printf '\n%s\n'`처럼 개행을 먼저 넣어야 합니다.
- 릴리스 서명 설정은 `plugins/with-android-overlay.js`가 prebuild 시 `signingConfigs.release`를 주입합니다.
