# Android 시스템 오버레이 요구사항

Juq의 시스템 오버레이는 Android 전용 네이티브 구현(`plugins/with-android-overlay.js` + Kotlin)으로 제공된다. 앱 내부 각도기 잠금·해제는 그대로 유지되며, 시스템 오버레이의 잠금은 아래 네이티브 창 플래그로 처리된다.

Android 공식 문서에 따르면 다른 앱 위 창에는 `SYSTEM_ALERT_WINDOW` 특별 권한과 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY` 창 유형이 필요하다. 이 창 유형은 일반 앱 활동 창보다 위에 표시되지만 상태 표시줄이나 IME 같은 핵심 시스템 창보다는 아래에 놓인다. 잠금 상태에서 다른 앱의 터치를 통과시키려면 네이티브 창에 `FLAG_NOT_TOUCHABLE`을 적용하고, 해제 상태에서만 터치 가능 플래그를 복원하는 방식이 적합하다.

Expo Go 및 현재 관리형 JavaScript 앱만으로는 이 Android 시스템 창·백그라운드 서비스를 제공할 수 없다. 실제 기능을 배포하려면 Android 네이티브 모듈, 시스템 오버레이 권한 설정 화면 유도, 포그라운드 서비스, 그리고 커스텀 개발 빌드 또는 네이티브 APK 빌드가 필요하다.

권한 설정 화면 이동에는 `expo-intent-launcher`의 `startActivityAsync`와 Android `MANAGE_OVERLAY_PERMISSION` 액션을 사용할 수 있다. 이는 사용자가 특별 권한을 검토·승인하는 시스템 설정 화면을 여는 용도이며, 앱이 권한을 자동 승인하는 기능은 아니다. 현재는 네이티브 모듈의 `requestPermission()`이 같은 설정 화면을 열고, `expo-intent-launcher`는 모듈이 없는 빌드의 대체 경로로 남아 있다.

## 구현 구조

| 파일 | 역할 |
| --- | --- |
| `plugins/with-android-overlay.js` | Expo Config Plugin. `expo prebuild` 시 권한·서비스 선언, Kotlin 소스 복사, `MainApplication` 패키지 등록을 자동화한다. |
| `plugins/android-overlay/kotlin/OverlayView.kt` | 투명 360° 각도기 렌더링(1°/10°/30° 눈금, 0° 강조, 선택적 120° 3섹터), 슬롯 3개의 방위각 선(빨강·파랑·초록)과 `1) 45.2° NE` 형식 배지, raw 좌표 드래그 이동·핀치 확대. |
| `OverlayService.kt` | 포그라운드 서비스. `TYPE_APPLICATION_OVERLAY` 각도기 창과 플로팅 칩 창(잠금/120°/지우기/닫기)을 관리하고, 잠금 시 `FLAG_NOT_TOUCHABLE`을 적용한다. |
| `OverlayModule.kt` / `OverlayPackage.kt` | RN 브리지: `hasPermission`, `requestPermission`, `startOverlay`, `stopOverlay`, `isRunning`, `setLocked`, `setSectors`, `clearAngles`(+`OverlayStateChanged` 이벤트). |
| `lib/native-overlay.ts` | JS 래퍼. 웹·iOS·Expo Go에서는 안전하게 비활성 상태를 반환한다. |

### 매니페스트에 추가되는 항목

- `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`
- `<service android:name="<package>.overlay.OverlayService" android:foregroundServiceType="specialUse" android:stopWithTask="false">` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`

### 빌드·배포

`.github/workflows/android-apk.yml`이 `ubuntu-latest`에서 JDK 17 + Android SDK로 `expo prebuild` → `./gradlew assembleRelease`를 실행하고, CI에서 생성한 릴리스 키(`keytool`)로 `zipalign`·`apksigner` 서명한 `juq-360-release.apk`를 GitHub Release에 게시한다. `EXPO_TOKEN`은 더 이상 필요하지 않다.

## 공식 참고 자료

- [Android `SYSTEM_ALERT_WINDOW` 권한](https://developer.android.com/reference/android/Manifest.permission#SYSTEM_ALERT_WINDOW)
- [Android `TYPE_APPLICATION_OVERLAY` 창 유형](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)
- [Expo IntentLauncher](https://docs.expo.dev/versions/latest/sdk/intent-launcher/)

## v2 동작 메모

### 앱 실행 시 자동 시작

`app/(tabs)/index.tsx`는 앱이 포그라운드로 올 때마다(`AppState` `active`, 최초 마운트 포함) `hasPermission()`과 실행 상태를 다시 읽는다.

- 권한이 있고 아직 실행 중이 아니면 곧바로 `startOverlay()`를 호출해 각도기를 자동으로 띄운다.
- 권한이 없으면 Android의 ‘다른 앱 위에 표시’ 설정 화면(`ACTION_MANAGE_OVERLAY_PERMISSION`)으로 **세션당 1회** 자동 이동한다. 사용자가 거부하고 돌아와도 다시 열지 않고, 화면의 `권한` 버튼으로 명시적으로 재시도할 수 있다.
- 권한 화면에서 허용하고 앱으로 돌아오면 `active` 이벤트에서 권한을 다시 확인해 자동으로 켠다.

### 드래그 지터 제거

오버레이 창은 `event.rawX`/`event.rawY`(화면 절대좌표)만 사용한다. `ACTION_DOWN` 시점의 창 위치와 손가락 위치를 저장하고, 이동 중에는

```
winX = startWinX + (rawX - startRawX)
winY = startWinY + (rawY - startRawY)
```

로 계산한다. 창 내부 상대좌표(`event.x`/`event.y`)로 누적 이동하던 방식은 창이 움직이는 순간 좌표 기준이 같이 움직여 흔들렸다. 추가로

- 드래그 판정 임계값은 10dp로 두어 손가락 떨림을 무시한다.
- `ScaleGestureDetector`가 핀치를 시작하면 진행 중인 드래그를 끝내고(`onDragEnd`) 멀티터치가 끝날 때까지 창 이동을 막는다(`suppressDrag`).
- 임계값을 넘는 순간에도 시작 기준점은 `ACTION_DOWN` 좌표이므로 손가락과 창이 1:1로 붙어 움직인다.

### 최대 3개 각도

`OverlayView`는 슬롯 3개(`readings[0..2]`)를 두고 `nextSlot`을 0→1→2→0으로 순환시킨다. 슬롯 번호가 곧 색과 배지 번호이므로, 네 번째 측정은 1번(빨강) 슬롯을 교체한다. 플로팅 칩의 `지우기`(=`ACTION_CLEAR_ANGLES`)는 세 슬롯을 한 번에 비우고, 서비스는 활성 각도를 `OverlayStateChanged`의 `angles`(`"45.2|165.0"`)로 JS에 알린다.
