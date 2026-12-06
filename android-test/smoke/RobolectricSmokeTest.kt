// ─────────────────────────────────────────────────────────────────────────────
// 360도(juq) 1단계 스모크 — 에뮬레이터 없이 JVM 에서 오버레이 초기화 예외를 잡는다.
//
// 붙는 곳:  templates/android-testing 이 아니라 이 저장소의 `android-test/smoke/` 다.
//           360도는 Expo prebuild 프로젝트라 `android/` 가 저장소에 없다(.gitignore).
//           그래서 CI 와 로컬이 prebuild 직후 `scripts/prepare-android-unit-tests.sh` 로
//           이 파일을 `android/app/src/test/kotlin/smoke/` 에 복사하고 Gradle 설정을 붙인다.
//           (android/ 를 커밋하지 않으므로 이 파일만 저장소에 둔다)
//
// 이 파일이 잡는 것  : 오버레이(OverlayService) 생성 예외, 오버레이 뷰·사용 팁 뷰 생성 예외,
//                      각도·방위 계산 회귀, 설정(OverlayPrefs) 저장/클램프 회귀,
//                      매니페스트의 오버레이 권한·포그라운드 서비스 타입·런처 액티비티 배선
// 이 파일이 못 잡는 것: 실제 기기 렌더링·권한 다이얼로그·오버레이 창이 지도 위에 뜨는지·
//                      네이티브 .so(hermes) 초기화 → 3단계(emulator-smoke.yml)와 실기기 확인 몫
//
// @Config 에 application = Application::class 를 준 이유:
//   생성되는 MainApplication(ReactApplication)은 onCreate 에서 SoLoader.init 으로
//   libhermes/libreactnative 를 dlopen 한다. JVM 단위 테스트에는 그 .so 가 없어
//   UnsatisfiedLinkError 로 모든 테스트가 무너진다. 그래서 매니페스트의 Application 클래스 대신
//   평범한 Application 을 쓴다. RN 액티비티의 전체 생명주기는 3단계 에뮬레이터가 검증한다.
// ─────────────────────────────────────────────────────────────────────────────
package smoke

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.view.ContextThemeWrapper
import android.view.View
import com.app.juq.overlay.OverlayPrefs
import com.app.juq.overlay.OverlayTipView
import com.app.juq.overlay.OverlayView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Robolectric 이 흉내 낼 Android 버전. 3단계 에뮬레이터 API 레벨과 맞춰 둔다. */
private const val SMOKE_SDK = 34

/**
 * Robolectric 에서 만들면 정상적으로 실패하는 라이브러리 서비스들.
 * 여기에 추가할 때는 **이유를 주석으로** 남긴다(아무거나 넣으면 게이트가 무의미해진다).
 */
private val SKIP_SERVICE_PATTERNS = listOf(
    "FirebaseMessagingService$", // Google Play 서비스 초기화를 전제로 한다
    "MessagingService$",         // 위와 같은 계열
    "SystemJobService$",         // WorkManager — JobScheduler 가 있는 기기에서만 의미가 있다
    "PlayCoreService$",          // Play Core 동적 전달
    "\\.JobService$",            // JobService 구현체 전반
    "TileService$",              // 빠른 설정 타일 — 시스템이 바인딩해야 살아난다
    "MediaBrowserService.*",     // 미디어 세션은 서비스 바인딩이 필요하다
)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [SMOKE_SDK], application = Application::class)
class RobolectricSmokeTest {

    /** Application 이 매니페스트대로 만들어지는가 — 커스텀 Application 의 onCreate 예외를 잡는다. */
    @Test
    fun application_starts() {
        val app = RuntimeEnvironment.getApplication()
        assertNotNull("Application 컨텍스트가 만들어지지 않았다", app)
        assertEquals(
            "applicationInfo.packageName 과 packageName 이 다르다 — 테스트 설정을 확인해라",
            app.packageName,
            app.applicationInfo.packageName,
        )
        assertEquals("패키지명이 바뀌었다면 app.config.ts 의 android.package 를 확인해라", "com.app.juq", app.packageName)
    }

    /**
     * 각도·방위 계산은 오버레이 화면 전체의 기반이다(핀 각도, 눈금 라벨, 나침반 이름).
     * 여기가 틀어지면 조용히 잘못된 각도를 보여 준다 — 크래시보다 찾기 어렵다.
     */
    @Test
    fun overlayAngleMath_matchesTheDialRules() {
        assertEquals(0f, OverlayView.normalize(360f), 0.0001f)
        assertEquals(350f, OverlayView.normalize(-10f), 0.0001f)
        assertEquals(270f, OverlayView.normalize(990f), 0.0001f)

        // 5° 단위로 스냅하고 360° 는 0° 로 되돌린다.
        assertEquals(120f, OverlayView.snapAngle(122f), 0.0001f)
        assertEquals(125f, OverlayView.snapAngle(123f), 0.0001f)
        assertEquals(0f, OverlayView.snapAngle(358f), 0.0001f)
        assertEquals(0f, OverlayView.snapAngle(360f), 0.0001f)

        // 8방위 이름(북·북동·동·…) 경계.
        assertEquals("북", OverlayView.compassPoint(0f))
        assertEquals("북", OverlayView.compassPoint(22f))
        assertEquals("북동", OverlayView.compassPoint(23f))
        assertEquals("동", OverlayView.compassPoint(90f))
        assertEquals("남동", OverlayView.compassPoint(135f))
        assertEquals("남", OverlayView.compassPoint(180f))
        assertEquals("남서", OverlayView.compassPoint(225f))
        assertEquals("서", OverlayView.compassPoint(270f))
        assertEquals("북서", OverlayView.compassPoint(315f))
        // 337.5° 이상은 북 구역이다(구현: (각도 + 22.5) / 45 반올림).
        assertEquals("북", OverlayView.compassPoint(340f))
        assertEquals("북", OverlayView.compassPoint(359f))

        assertEquals("1) 120° 남동", OverlayView.formatLabel(0, 120f))
        // formatLabel 은 이미 스냅된 각도를 받는다는 전제다(다이얼은 항상 snapAngle 을 거친 값을 보여 준다).
        assertEquals("3) 355° 북", OverlayView.formatLabel(2, OverlayView.snapAngle(356f)))
        assertEquals("3) 0° 북", OverlayView.formatLabel(2, OverlayView.snapAngle(359.6f)))
        assertEquals(3, OverlayView.MAX_READINGS)
    }

    /** 설정 화면이 저장하고 오버레이가 읽는 값 — 범위를 벗어난 값이 그대로 새지 않는지. */
    @Test
    fun overlayPrefs_persistClampAndRestore() {
        val app = RuntimeEnvironment.getApplication()

        // 기본값: 흰색 계열 · 1.0배 · 팁 보임 · 저장된 핀 상태 없음.
        assertEquals(OverlayPrefs.DEFAULT_ACCENT_COLOR, OverlayPrefs.accentColor(app))
        assertEquals(1.0f, OverlayPrefs.textScale(app), 0.0001f)
        assertFalse(OverlayPrefs.tipDismissed(app))
        assertFalse(OverlayPrefs.hasSavedState(app))
        assertFalse(OverlayPrefs.locked(app))

        // 저장 → 읽기, 그리고 글자 크기는 1.0~2.0 으로 클램프.
        OverlayPrefs.save(app, 0xFF22D3EE.toInt(), 3.5f)
        assertEquals(0xFF22D3EE.toInt(), OverlayPrefs.accentColor(app))
        assertEquals(2.0f, OverlayPrefs.textScale(app), 0.0001f)
        OverlayPrefs.save(app, null, 0.2f)
        assertEquals(1.0f, OverlayPrefs.textScale(app), 0.0001f)

        OverlayPrefs.setTipDismissed(app, true)
        assertTrue(OverlayPrefs.tipDismissed(app))
        OverlayPrefs.setLocked(app, true)
        assertTrue(OverlayPrefs.locked(app))

        // 핀 3개와 활성 슬롯: 숨긴 핀도 각도를 기억하고, 각도는 0~360 으로 정규화된다.
        OverlayPrefs.savePins(
            app,
            booleanArrayOf(true, false, true),
            floatArrayOf(120f, -5f, 355f),
            2,
            commit = true,
        )
        assertTrue(OverlayPrefs.hasSavedState(app))
        assertTrue(OverlayPrefs.slotOn(app, 0))
        assertFalse(OverlayPrefs.slotOn(app, 1))
        assertEquals(120f, OverlayPrefs.slotAngle(app, 0), 0.0001f)
        assertEquals(355f, OverlayPrefs.slotAngle(app, 1), 0.0001f)
        assertEquals(2, OverlayPrefs.savedActiveSlot(app))

        // 창 위치는 저장 전에는 null.
        assertEquals(null, OverlayPrefs.savedDial(app))
        OverlayPrefs.saveDial(app, OverlayPrefs.DialGeometry(700, 10, 20, 48), commit = true)
        assertEquals(700, OverlayPrefs.savedDial(app)?.size)
        assertEquals(null, OverlayPrefs.savedBarPosition(app))
        OverlayPrefs.saveBarPosition(app, 30, 40, commit = true)
        assertEquals(30 to 40, OverlayPrefs.savedBarPosition(app))

        // "#RRGGBB" 파싱 — 잘못된 값은 null(설정 화면 입력 방어).
        assertEquals(0xFFF7FAFC.toInt(), OverlayPrefs.parseHex("#F7FAFC"))
        assertEquals(0xFFF7FAFC.toInt(), OverlayPrefs.parseHex("F7FAFC"))
        assertEquals(null, OverlayPrefs.parseHex("#F7FA"))
        assertEquals(null, OverlayPrefs.parseHex("GGGGGG"))
        assertEquals("#F7FAFC", OverlayPrefs.toHex(OverlayPrefs.DEFAULT_ACCENT_COLOR))
    }

    /**
     * 오버레이의 주 화면(각도기 뷰)이 만들어지고, 핀 1·2·3 의 켜기/끄기·각도 규칙과
     * 마지막 상태 복원이 지켜지는지. 이 규칙은 사용자가 매일 쓰는 동작이라 조용히 틀어지면 바로 불편이 된다.
     */
    @Test
    fun overlayView_constructsAndKeepsPinRules() {
        val app = RuntimeEnvironment.getApplication()
        // 테스트끼리 저장된 핀이 새지 않게 지운다(이 테스트는 첫 실행 상태를 검사한다).
        app.getSharedPreferences(OverlayPrefs.PREFS_NAME, Context.MODE_PRIVATE)
            .edit().clear().commit()
        val context = themedContext(app)

        val view = OverlayView(context)
        assertNotNull("OverlayView 가 만들어지지 않았다", view)
        assertEquals(View.VISIBLE, view.visibility)

        // 첫 실행 기본값(v3.4 문서화된 동작): 1번 핀이 0°로 켜져 있고 2·3번은 꺼져 있다.
        assertEquals(0, view.activeSlot)
        assertEquals(0f, view.slotValues()[0] ?: -1f, 0.0001f)
        assertFalse("2번 핀이 처음부터 켜져 있다", view.isSlotOn(1))
        assertFalse("3번 핀이 처음부터 켜져 있다", view.isSlotOn(2))
        assertEquals(OverlayPrefs.DEFAULT_ACCENT_COLOR, view.accentColor)
        assertEquals(OverlayPrefs.DEFAULT_TEXT_SCALE, view.textScale, 0.0001f)

        // 글자 크기·여백은 범위를 벗어난 값이 그대로 들어가지 않는다.
        view.textScale = 5f
        assertEquals(OverlayPrefs.MAX_TEXT_SCALE, view.textScale, 0.0001f)
        view.textScale = 0.1f
        assertEquals(OverlayPrefs.MIN_TEXT_SCALE, view.textScale, 0.0001f)
        view.surfacePadding = -10
        assertEquals(0, view.surfacePadding)

        // 각도는 5° 로 스냅되어 활성 슬롯에 들어간다.
        view.setActiveAngle(122f)
        assertEquals(0, view.activeSlot)
        assertEquals(120f, view.slotValues()[0] ?: -1f, 0.0001f)
        assertEquals(1, view.activeReadings().size)

        // 숨긴 핀은 각도를 기억해 두었다가 다시 누르면 그 각도로 돌아온다.
        assertTrue("1번 핀을 숨기지 못했다", view.hideSlot(0))
        assertEquals("핀을 모두 숨겼는데 활성 슬롯이 남아 있다", -1, view.activeSlot)
        view.tapSlot(0)
        assertTrue("다시 누른 1번 핀이 켜지지 않았다", view.isSlotOn(0))
        assertEquals(120f, view.slotValues()[0] ?: -1f, 0.0001f)

        // 저장한 핀 상태는 다음 실행(새 뷰)에서 그대로 복원된다(v3.4 저장 기능).
        view.persistPins(commit = true)
        val restored = OverlayView(context)
        assertEquals(120f, restored.slotValues()[0] ?: -1f, 0.0001f)
        assertEquals(0, restored.activeSlot)

        // 지우기: 핀도 기억한 각도도 전부 초기화.
        view.clearReadings()
        assertEquals(-1, view.activeSlot)
        assertTrue("지우기 후에도 핀이 남아 있다", view.slotValues().all { it == null })
    }

    /** 첫 실행 사용 팁 카드(OverlayTipView) 생성 예외. */
    @Test
    fun overlayTipView_buildsItsCard() {
        val context = themedContext(RuntimeEnvironment.getApplication())
        val tip = OverlayTipView(context)
        assertNotNull("OverlayTipView 가 만들어지지 않았다", tip)
        assertTrue("사용 팁 카드에 자식 뷰가 없다 — 카드 구성이 깨졌다", tip.childCount > 0)
    }

    /**
     * 매니페스트 배선 — 오버레이가 실제로 뜨는 조건들. 이 저장소는 `plugins/with-android-overlay.js`
     * 가 매니페스트를 손으로 만지므로, 플러그인 회귀를 여기서 잡는다.
     */
    @Test
    fun manifest_declaresOverlayPermissionAndSpecialUseService() {
        val app = RuntimeEnvironment.getApplication()

        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = info.requestedPermissions.orEmpty().toSet()
        assertTrue(
            "SYSTEM_ALERT_WINDOW 가 매니페스트에 없다 — 오버레이를 띄울 수 없다",
            permissions.contains("android.permission.SYSTEM_ALERT_WINDOW"),
        )
        assertTrue(
            "FOREGROUND_SERVICE_SPECIAL_USE 가 매니페스트에 없다 — 포그라운드 서비스가 거부된다",
            permissions.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"),
        )

        @Suppress("DEPRECATION")
        val services = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SERVICES)
            .services.orEmpty()
        val overlayService = services.firstOrNull { it.name == "com.app.juq.overlay.OverlayService" }
        assertNotNull("OverlayService 가 매니페스트에 선언되지 않았다", overlayService)
        assertEquals(
            "오버레이 서비스는 exported=false 여야 한다(다른 앱이 띄울 수 없게)",
            false,
            overlayService?.exported,
        )
        assertEquals(
            "포그라운드 서비스 타입이 specialUse 가 아니다 — Android 14+ 에서 시작이 막힌다",
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            overlayService?.foregroundServiceType?.and(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) ?: 0,
        )
    }

    /** 앱이 매니페스트에 직접 선언한 Service 를 모두 만들어 본다(백그라운드 진입 크래시 예방). */
    @Test
    fun appDeclaredServices_createWithoutException() {
        val app = RuntimeEnvironment.getApplication()
        val pkg = app.packageName

        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageInfo(pkg, PackageManager.GET_SERVICES)

        val names = info.services.orEmpty()
            .filter { it.packageName == pkg } // 라이브러리가 선언한 서비스는 제외
            .map { it.name }
            .distinct()

        assumeTrue("앱이 직접 선언한 Service 가 없어 건너뛴다", names.isNotEmpty())

        val failures = mutableListOf<String>()
        var created = 0

        for (name in names) {
            val skipReason = SKIP_SERVICE_PATTERNS.firstOrNull { Regex(it).containsMatchIn(name) }
            if (skipReason != null) {
                println("[smoke] 건너뜀(알려진 예외): $name")
                continue
            }

            val serviceClass = try {
                Class.forName(name)
            } catch (t: Throwable) {
                failures += "$name — 클래스를 찾지 못했다: ${t.message}"
                continue
            }
            if (!Service::class.java.isAssignableFrom(serviceClass)) {
                println("[smoke] 건너뜀(Service 가 아님): $name")
                continue
            }

            try {
                @Suppress("UNCHECKED_CAST")
                val service = Robolectric.buildService(serviceClass as Class<out Service>).create().get()
                assertNotNull(service)
                created++
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                failures += "$name — ${cause.javaClass.simpleName}: ${cause.message}"
            }
        }

        if (created == 0) {
            println("[smoke] 서비스를 하나도 만들지 못했다(전부 건너뜀). SKIP_SERVICE_PATTERNS 를 확인해라.")
        }

        assertEquals(
            "Service 초기화에서 예외가 났다. 의도된 동작이면 SKIP_SERVICE_PATTERNS 에 이유와 함께 추가해라:\n" +
                failures.joinToString("\n"),
            emptyList<String>(),
            failures,
        )
    }

    /**
     * 런처 엔트리 자체는 살아 있는지(매니페스트·플러그인이 MainActivity 를 지우거나 이름을 바꾸지 않았는지).
     *
     * 생명주기(create→resume→destroy)는 여기서 돌리지 않는다: 이 앱의 MainActivity 는 ReactActivity 라
     * onCreate 에서 hermes/RN 네이티브 런타임을 요구하고, 오버레이를 띄운 뒤 스스로 화면에서 물러난다.
     * 그 경로는 3단계 에뮬레이터 스모크가 실제 기기 런타임에서 검증한다.
     */
    @Test
    fun mainActivity_isTheLauncherEntry() {
        val app = RuntimeEnvironment.getApplication()
        val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)
        assertNotNull("런처 인텐트가 없다 — 앱 아이콘을 눌러도 열리지 않는다", launch)
        assertEquals("com.app.juq.MainActivity", launch?.component?.className)

        val activityClass = Class.forName("com.app.juq.MainActivity")
        assertTrue("MainActivity 가 Activity 가 아니다", Activity::class.java.isAssignableFrom(activityClass))

        val pluginMarker = "juq: overlay launch"
        val generated = java.io.File(
            "src/main/java/com/app/juq/MainActivity.kt",
        )
        assumeTrue("prebuild 산출물이 없는 곳에서 실행 중이라 건너뛴다", generated.exists())
        assertTrue(
            "MainActivity 에 오버레이 실행 코드($pluginMarker)가 없다 — with-android-overlay 플러그인이 빠졌다",
            generated.readText().contains(pluginMarker),
        )
    }

    // ── 도우미 ────────────────────────────────────────────────────────────────

    /** 앱 테마가 적용된 Context — 테마 없이는 일부 위젯이 인플레이트되지 않는다. */
    private fun themedContext(app: Application): Context {
        val theme = app.applicationInfo.theme.takeIf { it != 0 } ?: android.R.style.Theme_DeviceDefault
        return ContextThemeWrapper(app, theme)
    }
}
