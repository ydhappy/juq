# Android 시스템 오버레이 요구사항

360도의 시스템 오버레이는 Android 전용 네이티브 구현(`plugins/with-android-overlay.js` + Kotlin)으로 제공된다. 앱 내부 프리뷰 각도기는 권한이 없을 때의 대체 화면으로 남아 있고, 시스템 오버레이의 잠금은 아래 네이티브 창 플래그로 처리된다.

Android 공식 문서에 따르면 다른 앱 위 창에는 `SYSTEM_ALERT_WINDOW` 특별 권한과 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY` 창 유형이 필요하다. 이 창 유형은 일반 앱 활동 창보다 위에 표시되지만 상태 표시줄이나 IME 같은 핵심 시스템 창보다는 아래에 놓인다. 잠금 상태에서 다른 앱의 터치를 통과시키려면 네이티브 창에 `FLAG_NOT_TOUCHABLE`을 적용하고, 해제 상태에서만 터치 가능 플래그를 복원하는 방식이 적합하다.

Expo Go 및 관리형 JavaScript 앱만으로는 이 Android 시스템 창·백그라운드 서비스를 제공할 수 없다. 실제 기능을 배포하려면 Android 네이티브 모듈, 시스템 오버레이 권한 설정 화면 유도, 포그라운드 서비스, 그리고 커스텀 개발 빌드 또는 네이티브 APK 빌드가 필요하다.

권한 설정 화면 이동에는 `expo-intent-launcher`의 `startActivityAsync`와 Android `MANAGE_OVERLAY_PERMISSION` 액션을 사용할 수 있다. 이는 사용자가 특별 권한을 검토·승인하는 시스템 설정 화면을 여는 용도이며, 앱이 권한을 자동 승인하는 기능은 아니다. 네이티브 모듈의 `requestPermission()`과 `MainActivity`의 자동 이동이 같은 설정 화면을 열고, `expo-intent-launcher`는 모듈이 없는 빌드의 대체 경로로 남아 있다.

## 구현 구조 (v3)

| 파일 | 역할 |
| --- | --- |
| `plugins/with-android-overlay.js` | Expo Config Plugin. `expo prebuild` 시 권한·서비스 선언, Kotlin 소스 복사, `MainApplication` 패키지 등록, `MainActivity` 실행 동작 주입, `android:launchMode="singleTask"` 지정. |
| `OverlayPrefs.kt` | 오버레이 설정(통일 색상·글자 크기) SharedPreferences(`juq_overlay_settings`). |
| `OverlayView.kt` | 투명 360° 각도기 렌더링(1°/10°/30° 눈금, 0° 강조, 항상 켜진 120° 3섹터), 슬롯 3개의 각도선(통일 색상 + 번호 캡), `1) 45.2° NE` 배지, 가운데 허브 드래그·핀치. |
| `OverlayService.kt` | 포그라운드 서비스. `TYPE_APPLICATION_OVERLAY` 각도기 창과 플로팅 메뉴바 창(`⋮⋮` `1` `2` `3` `지우기` `잠금` `⚙️` `✕`)을 관리하고, 잠금 시 `FLAG_NOT_TOUCHABLE`을 적용한다. |
| `OverlayModule.kt` / `OverlayPackage.kt` | RN 브리지: `hasPermission`, `requestPermission`, `startOverlay`, `stopOverlay`, `isRunning`, `setLocked`, `clearAngles`, `getSettings`, `setSettings`, `moveTaskToBack`, `consumeLaunchMode` (+ `OverlayStateChanged`·`OverlayLaunchMode` 이벤트). |
| `lib/native-overlay.ts` | JS 래퍼. 웹·iOS·Expo Go에서는 안전하게 비활성 상태를 반환한다. |

### 매니페스트에 추가되는 항목

- `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`
- `<service android:name="<package>.overlay.OverlayService" android:foregroundServiceType="specialUse" android:stopWithTask="false">` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`
- `MainActivity`의 `android:launchMode="singleTask"` (앱을 다시 열 때 같은 액티비티를 재사용)

### 빌드·배포

`.github/workflows/android-apk.yml`이 `ubuntu-latest`에서 JDK 17 + Android SDK로 `expo prebuild` → `./gradlew assembleRelease`를 실행하고, CI에서 생성한 릴리스 키(`keytool`)로 `zipalign`·`apksigner` 서명한 APK를 GitHub Release에 게시한다. `EXPO_TOKEN`은 필요하지 않다. CI 자산 이름은 워크플로의 `APK_NAME`(현재 `juq-360-release.apk`)을 따르며, `package.json`·README의 로컬 빌드는 `angle360.apk`를 쓴다.

## 공식 참고 자료

- [Android `SYSTEM_ALERT_WINDOW` 권한](https://developer.android.com/reference/android/Manifest.permission#SYSTEM_ALERT_WINDOW)
- [Android `TYPE_APPLICATION_OVERLAY` 창 유형](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#TYPE_APPLICATION_OVERLAY)
- [Expo IntentLauncher](https://docs.expo.dev/versions/latest/sdk/intent-launcher/)

## v3 동작 메모

### 앱 실행 = 오버레이만

`MainActivity`에 주입되는 `onResume()`/`onNewIntent()`가 실행을 판단한다.

- `OverlayModule.consumeSettingsRequest()`가 참이면(= 오버레이의 ⚙️) **설정 화면만** 보여주고 앱을 뒤로 보내지 않는다.
- 그 외에는 권한이 있을 때 `startForegroundService(ACTION_START)` 후 `moveTaskToBack(true)`로 앱 화면을 감춘다. 사용자가 보고 있던 지도·런처 위에 각도기만 남는다.
- 권한이 없으면 `ACTION_MANAGE_OVERLAY_PERMISSION` 설정 화면을 **프로세스당 1회** 연다. 허용하고 돌아오면 `onResume`에서 권한을 다시 확인해 오버레이를 켜고 앱을 감춘다. 거부하고 돌아오면 앱 화면(권한 버튼이 있는 대체 화면)이 남는다.
- `OverlayModule.settingsScreenActive`는 설정 화면이 떠 있는 동안 단순 복귀(`onResume`)로 앱이 사라지지 않게 막는다.

### 슬롯 3개와 `1` `2` `3` `지우기`

`OverlayView.toggleSlot(slot)`가 세 가지를 한 곳에서 처리한다.

| 상태 | 동작 |
| --- | --- |
| 슬롯이 꺼져 있음 | 0°로 켜고 활성 슬롯으로 선택 |
| 슬롯이 켜져 있고 다른 슬롯이 활성 | 그 슬롯을 활성으로 전환(값 유지) |
| 슬롯이 켜져 있고 이미 활성 | 그 슬롯만 끔(다른 슬롯이 있으면 그쪽이 활성) |

각도기 위 터치·드래그는 `setActiveAngle()`로 활성 슬롯(없으면 빈 첫 슬롯, 그것도 없으면 1번)의 값을 바꾼다. 드래그 중에는 화면만 갱신하고(`notify = false`), 손을 떼면 최종값을 서비스·JS에 알린다. `지우기`(`ACTION_CLEAR_ANGLES`)는 세 슬롯을 모두 비우고 활성 슬롯을 없앤다.

### 통일 색상·글자 크기

`OverlayPrefs`가 `accent_color`(int)·`text_scale`(float)을 저장한다. 설정 화면의 `OverlayModule.setSettings()`가 저장 후 `ACTION_APPLY_SETTINGS`로 실행 중인 서비스에 알리고, 서비스가 `OverlayView.accentColor`·`textScale`을 갱신하면 원·눈금·숫자·120° 가이드·각도선·배지가 한 번에 다시 그려진다.

### 드래그 지터 제거

오버레이 창은 `event.rawX`/`event.rawY`(화면 절대좌표)만 사용한다. 가운데 허브를 누른 채 드래그하면 `ACTION_DOWN` 시점의 창 위치·손가락 위치를 저장하고,

```
winX = startWinX + (rawX - startRawX)
winY = startWinY + (rawY - startRawY)
```

로 계산한다. 창 내부 상대좌표로 누적 이동하던 방식은 창이 움직이는 순간 좌표 기준이 같이 움직여 흔들렸다. 드래그 판정 임계값은 10dp이고, `ScaleGestureDetector`가 핀치를 시작하면 진행 중인 드래그를 끝낸 뒤 멀티터치가 끝날 때까지 창 이동을 막는다(`suppressTouch`). 플로팅 메뉴바도 같은 raw 좌표 방식으로 움직이며 화면 밖으로 나가지 않게 클램프한다.

### 터치 충돌 정리

| 위치 | 동작 |
| --- | --- |
| 각도기 안쪽 | 활성 슬롯의 각도 변경(누르는 즉시, 드래그하면 연속) |
| 각도기 가운데 허브(반경 44dp) | 오버레이 창 이동 |
| 두 손가락 | 확대·축소 + 초점 이동 |
| 메뉴바 `⋮⋮`·`360도` 라벨 | 메뉴바 이동 |
| 메뉴바 버튼 | 슬롯 전환·지우기·잠금·설정·종료 |
