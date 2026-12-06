# Android 시스템 오버레이 요구사항

360도의 시스템 오버레이는 Android 전용 네이티브 구현(`plugins/with-android-overlay.js` + Kotlin)으로 제공된다. 앱 내부 프리뷰 각도기는 권한이 없을 때의 대체 화면으로 남아 있고, 시스템 오버레이의 잠금은 아래 네이티브 창 플래그로 처리된다.

Android 공식 문서에 따르면 다른 앱 위 창에는 `SYSTEM_ALERT_WINDOW` 특별 권한과 `WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY` 창 유형이 필요하다. 이 창 유형은 일반 앱 활동 창보다 위에 표시되지만 상태 표시줄이나 IME 같은 핵심 시스템 창보다는 아래에 놓인다. 잠금 상태에서 다른 앱의 터치를 통과시키려면 네이티브 창에 `FLAG_NOT_TOUCHABLE`을 적용하고, 해제 상태에서만 터치 가능 플래그를 복원하는 방식이 적합하다.

Expo Go 및 관리형 JavaScript 앱만으로는 이 Android 시스템 창·백그라운드 서비스를 제공할 수 없다. 실제 기능을 배포하려면 Android 네이티브 모듈, 시스템 오버레이 권한 설정 화면 유도, 포그라운드 서비스, 그리고 커스텀 개발 빌드 또는 네이티브 APK 빌드가 필요하다.

권한 설정 화면 이동에는 `expo-intent-launcher`의 `startActivityAsync`와 Android `MANAGE_OVERLAY_PERMISSION` 액션을 사용할 수 있다. 이는 사용자가 특별 권한을 검토·승인하는 시스템 설정 화면을 여는 용도이며, 앱이 권한을 자동 승인하는 기능은 아니다. 네이티브 모듈의 `requestPermission()`과 `MainActivity`의 자동 이동이 같은 설정 화면을 열고, `expo-intent-launcher`는 모듈이 없는 빌드의 대체 경로로 남아 있다.

## 구현 구조 (v3.6.7)

| 파일 | 역할 |
| --- | --- |
| `plugins/with-android-overlay.js` | Expo Config Plugin. `expo prebuild` 시 권한·서비스 선언, Kotlin 소스 복사, `MainApplication` 패키지 등록, `MainActivity` 실행 동작 및 페이드 전환 주입, `android:launchMode="singleTask"` 지정. |
| `OverlayPrefs.kt` | 오버레이 설정(색상·글자 크기) 및 마지막 핀 상태·원판/메뉴바 위치 SharedPreferences(`juq_overlay_settings`). |
| `OverlayView.kt` | 투명 360° 각도기 렌더링(1°/10°/30° 눈금, `0` 표기, 1핀 기준 120° 3섹터), 슬롯 3개(`1`·`2`·`3` 고정 색상 + 번호 캡), `1) 120° 남동` 배지, 가운데 허브 드래그, 원판 중심 고정 핀치 확대·축소. |
| `OverlayService.kt` | 포그라운드 서비스. `TYPE_APPLICATION_OVERLAY` 각도기 창과 컴팩트 메뉴바(`1` `2` `3` `지우기` `잠금` `숨김` `⚙️` `✕`)를 관리하고, 잠금 시 `FLAG_NOT_TOUCHABLE`을 적용하며 상단 알림바 `숨김/다시 표시` 토글과 페이드 인을 제공한다. |
| `OverlayModule.kt` / `OverlayPackage.kt` | RN 브리지: `hasPermission`, `requestPermission`, `startOverlay`, `pauseOverlay`, `stopOverlay`, `showTips`, `exitApp`, `isRunning`, `setLocked`, `clearAngles`, `getSettings`, `setSettings`, `moveTaskToBack`, `consumeLaunchMode` (+ `OverlayStateChanged`·`OverlayLaunchMode` 이벤트). |
| `lib/native-overlay.ts` | JS 래퍼. 웹·iOS·Expo Go에서는 안전하게 비활성 상태를 반환한다. |

### 매니페스트에 추가되는 항목

- `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE`, `POST_NOTIFICATIONS`
- `<service android:name="<package>.overlay.OverlayService" android:foregroundServiceType="specialUse" android:stopWithTask="false">` + `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`
- `MainActivity`의 `android:launchMode="singleTask"` (앱을 다시 열 때 같은 액티비티를 재사용)

### 빌드·배포

`.github/workflows/android-apk.yml`이 `ubuntu-latest`에서 JDK 17 + Android SDK로 `expo prebuild` → `./gradlew assembleRelease`를 실행하고, CI에서 생성한 릴리스 키(`keytool`)로 `zipalign`·`apksigner` 서명한 APK를 GitHub Release에 게시한다. `EXPO_TOKEN`은 필요하지 않다. CI 자산 이름은 워크플로의 `APK_NAME`(현재 `angle360.apk`)을 따르며, `package.json`·README의 로컬 빌드도 같은 이름을 쓴다. v3.5.1부터는 릴리스 서명이 v1·v2·v3 스킴을 모두 포함하고, CI는 `apksigner verify`로 릴리스 키(`CN=yudami`) 서명을 확인한다.

APK는 Android 13(API 33) 이상 + `arm64-v8a` 전용이며, `expo-build-properties`로 R8 코드·리소스 축소를 켜고 `packagingOptions.jniLibs.useLegacyPackaging`으로 `.so`를 압축 저장한다. R8이 리플렉션 호출되는 RN 브리지(`OverlayModule`, `OverlayPackage`)를 지우지 않게 `extraProguardRules`에 `-keep class com.app.juq.** { *; }` 등이 들어간다. 오버레이는 브로드캐스트 리시버를 등록하지 않으므로 Android 13의 `RECEIVER_NOT_EXPORTED` 규칙과는 무관하다(서비스·`PendingIntent`만 사용, `PendingIntent` 플래그는 `FLAG_IMMUTABLE`).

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
- 사용자가 설정 화면에서 홈/최근 앱으로 나가면 `onUserLeaveHint()`가 설정 상태를 끝낸다. 앱 아이콘을 다시 누르면 `onNewIntent(forceOverlay = true)`로 오버레이가 정상적으로 다시 뜨고, 플래그가 남아 화면이 갇히지 않는다.

### 설정 화면 동안 오버레이 숨김

- ⚙️를 누르면 `OverlayService`가 설정 화면 액티비티를 앞으로 가져오기만 하고, 창 제거는 **액티비티가 실제로 resume한 뒤** `OverlayService.suspendIfRunning(this)`가 한다(서비스는 유지, `isSuspended = true`). 액티비티 시작이 조용히 차단되면 1.2초 뒤 오버레이를 그대로 되살리고 `설정을 열 수 없음`을 표시한다(v3.5 M-5).
- `MainActivity`도 설정 화면으로 들어갈 때 `OverlayService.suspendIfRunning(this)`를 호출해 이중으로 보장한다.
- 설정 화면(`app/settings.tsx`)이 마운트될 때 `pauseOverlay()`를 호출한다(이미 숨겨져 있으면 no-op).
- `오버레이로 돌아가기` / Android 뒤로가기 → `moveTaskToBack(true)`로 앱을 뒤로 보내고, **액티비티가 onStop된 뒤** `ACTION_SHOW_AFTER_LEAVE` → `ACTION_SHOW_DEFERRED`로 같은 뷰 인스턴스를 다시 붙인다. 바뀐 색·글자 크기가 적용되고, 설정 화면 위로 각도기가 한 프레임도 보이지 않는다. 측정값·잠금·창 위치는 그대로 유지된다(v3.5 M-6).
- `isRunning`은 `isRunning && !isSuspended`로 보고되고, 대체 화면의 포그라운드 동기화는 `suspended`일 때 오버레이를 깨우지 않는다.

### `✕` = 앱 완전 종료

- 오버레이 메뉴바 `✕` → `OverlayModule.finishApp()` + `stopSelf()`.
- 설정 화면 `✕` → `OverlayModule.exitApp()` (서비스 중지 + `finishApp()`).
- `finishApp()`은 `MainActivity`가 `onResume`마다 등록해 둔 `WeakReference<Activity>`로 `finishAndRemoveTask()`·`finishAffinity()`를 호출해 태스크와 최근 앱 목록에서 앱을 지운다.

### 슬롯 3개와 `1` `2` `3` `지우기`

`OverlayView.tapSlot(slot)`(짧은 탭)과 `OverlayView.hideSlot(slot)`(길게 누르기)가 나누어 처리한다.

| 상태 | 동작 |
| --- | --- |
| 슬롯이 꺼져 있음 | `lastAngles[slot]`(마지막 각도, 처음엔 0°)으로 켜고 활성 슬롯으로 선택 |
| 슬롯이 켜져 있고 다른 슬롯이 활성 | 그 슬롯을 활성으로 전환(값 유지) |
| 슬롯이 켜져 있고 이미 활성 | 짧은 탭: 그대로 선택 유지 / **길게 누르기: 핀을 숨기고 각도는 기억** |

각도기 위 터치·드래그는 `setActiveAngle()`로 활성 슬롯(없으면 빈 첫 슬롯, 그것도 없으면 1번)의 값을 바꾼다. 값은 항상 5° 단위로 스냅되고(`snapAngle`), 드래그 중에는 화면만 갱신하며(`notify = false`), 손을 떼면 최종값을 저장하고 서비스·JS에 알린다. `지우기`(`ACTION_CLEAR_ANGLES`)는 세 슬롯과 기억된 각도를 모두 0°로 되돌리고 활성 슬롯을 없앤다.

### 마지막 상태 저장과 복원

`OverlayPrefs`가 슬롯별 `slot_N_on`(켜짐)·`slot_N_angle`(마지막 각도), `active_slot`, `has_saved_state`, 그리고 `dial_size`·`dial_x`·`dial_y`·`bar_x`·`bar_y`를 저장한다. 각도·슬롯 변경은 `apply()`로 즉시, `✕` 종료와 `onDestroy`는 `commit()`으로 디스크에 확정한다. `OverlayView` 생성 시 `has_saved_state`가 true면 그대로 복원하고(모두 꺼진 상태도 유효한 상태로 복원), 저장값이 없는 첫 실행만 1번 0° 활성·2·3번 꺼짐으로 시작한다. 창 크기·위치는 화면 밖으로 나가지 않게 클램프한 뒤 복원한다.

### 통일 색상·글자 크기

`OverlayPrefs`가 `accent_color`(int)·`text_scale`(float)을 저장한다. 설정 화면의 `OverlayModule.setSettings()`가 저장 후 `ACTION_APPLY_SETTINGS`로 실행 중인 서비스에 알리고, 서비스가 `OverlayView.accentColor`·`textScale`을 갱신하면 원·눈금·숫자·120° 가이드·각도선·배지가 한 번에 다시 그려진다.

### 드래그 지터 제거

오버레이 창은 `event.rawX`/`event.rawY`(화면 절대좌표)만 사용한다. 가운데 허브를 누른 채 드래그하면 `ACTION_DOWN` 시점의 창 위치·손가락 위치를 저장하고,

```
winX = startWinX + (rawX - startRawX)
winY = startWinY + (rawY - startRawY)
```

로 계산한다. 창 내부 상대좌표로 누적 이동하던 방식은 창이 움직이는 순간 좌표 기준이 같이 움직여 흔들렸다. 드래그 판정 임계값은 10dp이고, `ScaleGestureDetector`가 핀치를 시작하면 진행 중인 드래그를 끝낸 뒤 멀티터치가 끝날 때까지 창 이동을 막는다(`suppressTouch`). 플로팅 메뉴바도 같은 raw 좌표 방식으로 움직이며 화면 밖으로 나가지 않게 클램프한다. v3.1부터는 `⋮⋮`·`360도` 라벨뿐 아니라 **메뉴바 컨테이너(`ControlBar`) 전체**가 드래그 핸들이다. `onInterceptTouchEvent`가 `ACTION_DOWN`의 raw 좌표를 기억했다가 이동이 시스템 `touchSlop`(약 8dp)을 넘으면 자식에게 `CANCEL`을 보내고 창을 움직이며, 그보다 짧은 누름은 그대로 버튼 클릭으로 전달된다.

### 핀치 확대·축소 안정화 (v3.1)

이전 구현은 `ScaleGestureDetector`의 뷰 로컬 `focusX/focusY`와 `scaleFactor`로 창의 `x·y·width·height`를 매 프레임 바꿨다. 창이 커지고 움직이는 순간 다음 프레임의 로컬 좌표 기준도 같이 바뀌어 **피드백 루프**가 생겼고, 이것이 확대/축소 중 각도기가 흔들리는 원인이었다.

이제는 두 번째 손가락이 닿는 순간의 값만 쓴다.

1. `beginPinch()`: 두 손가락 사이 거리(`pinchStartSpan`), 현재 창 크기(`pinchStartSize`)를 고정한다.
2. `updatePinch()`: 목표 크기 = `pinchStartSize × (현재 span / 시작 span)`. 변화량이 `max(2px, pinchStartSize × 0.008)`보다 작으면 무시(데드밴드)하고, 남은 차이의 절반만 따라가 스무딩한다.
3. 창 위치는 **두 손가락의 raw 중점**(`event.getRawX(1)` 등)을 중심으로만 계산한다. raw 좌표는 창 위치·크기와 무관하므로 피드백이 생기지 않는다.
4. 서비스는 `sizePx`가 2px 미만, 중심이 1px 미만 움직였으면 `updateViewLayout`을 아예 호출하지 않는다.

핀치 중에는 한 손가락 남은 상태를 무시하고, 모든 손가락이 떨어질 때까지 측정·드래그를 막아 각도가 튀지 않는다.

### 터치 충돌 정리

| 위치 | 동작 |
| --- | --- |
| 각도기 안쪽 | 활성 슬롯의 각도 변경(누르는 즉시, 드래그하면 연속) |
| 각도기 가운데 허브(반경 44dp) | 오버레이 창 이동 |
| 두 손가락 | 확대·축소 + 초점 이동 |
| 메뉴바 `⋮⋮`·`360도` 라벨·버튼 사이 여백 | 메뉴바 이동 |
| 메뉴바 버튼을 짧게 누름 | 슬롯 전환·지우기·잠금·설정·종료 |
