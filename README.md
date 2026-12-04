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

### 기기 설치와 사용

1. APK를 내려받아 설치합니다. (Android 설정에서 ‘출처를 알 수 없는 앱’ 허용 필요)
2. 앱의 `다른 앱 위 오버레이`에서 **권한**을 눌러 Android 설정의 **다른 앱 위에 표시**를 허용합니다.
3. **켜기**를 누르면 네이버지도·카카오맵 등 다른 앱 위에 360° 각도기가 뜹니다.
4. 플로팅 칩: `잠금`(터치를 지도로 통과) · `120°`(3섹터 가이드) · `닫기`.
5. 각도기 위를 짧게 터치하거나 길게 누르면 중심 기준 방위각과 빨간 방향선이 표시되고, 드래그하면 이동, 두 손가락으로 확대·축소합니다.

> 미서명 APK는 Android에서 설치가 거부되므로 워크플로는 항상 릴리스 키로 서명한 뒤 `apksigner verify`로 검증합니다.
