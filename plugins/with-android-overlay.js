const { execFileSync } = require("node:child_process");
const fs = require("node:fs");
const path = require("node:path");

let configPlugins;
try {
  configPlugins = require("@expo/config-plugins");
} catch (error) {
  configPlugins = require("expo/config-plugins");
}

const {
  withAndroidManifest,
  withAppBuildGradle,
  withDangerousMod,
  withGradleProperties,
  withMainActivity,
  withMainApplication,
} = configPlugins;

const PERMISSIONS = [
  "android.permission.SYSTEM_ALERT_WINDOW",
  "android.permission.FOREGROUND_SERVICE",
  "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
  "android.permission.POST_NOTIFICATIONS",
];

const KOTLIN_DIR = path.join(__dirname, "android-overlay", "kotlin");
const KOTLIN_FILES = [
  "OverlayPrefs.kt",
  "OverlayView.kt",
  "OverlayTip.kt",
  "OverlayService.kt",
  "OverlayModule.kt",
  "OverlayPackage.kt",
];

// Marker written into the generated MainActivity so a second prebuild does not inject twice.
const MAIN_ACTIVITY_MARKER = "juq: overlay launch";

/**
 * Code appended to MainActivity: the app opens straight on the overlay.
 *
 * - ⚙️ in the overlay bar asks for the settings screen; the request travels through the module's
 *   static flag because the activity instance usually already exists (no intent extra needed).
 * - While the settings screen is in front the overlay windows are hidden, so nothing covers it.
 * - Leaving the app from the settings screen (Home / recents) ends that state, so tapping the app
 *   icon afterwards starts the overlay again instead of staying on the settings screen.
 * - Permission granted → start the foreground service and move the task to the back so no app UI
 *   is left on screen.
 * - Permission missing → open the Android "다른 앱 위에 표시" screen once per process and keep the
 *   app screen visible as the fallback where the permission button lives.
 */
const MAIN_ACTIVITY_SNIPPET = `
  // ${MAIN_ACTIVITY_MARKER} — the app shows the overlay instead of its own screen.
  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    resolveOverlayLaunch(forceOverlay = true)
  }

  override fun onResume() {
    super.onResume()
    resolveOverlayLaunch(forceOverlay = false)
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    // v3.5.4: 홈/최근 앱(실행된 앱들)으로 나가면 설정 팁을 닫고 앱 화면도 즉시 숨김 처리한다.
    try {
      OverlayService.dismissTipIfShown(this)
      if (OverlayModule.settingsScreenActive) {
        OverlayModule.notifyLaunchMode(OverlayModule.LAUNCH_MODE_OVERLAY)
      }
      moveTaskToBack(true)
    } catch (error: Throwable) {
      android.util.Log.e("JuqOverlay", "onUserLeaveHint", error)
    }
  }

  override fun onStop() {
    super.onStop()
    // The app task is really hidden now: close a tip that is still up (R-2) and let a deferred
    // "오버레이로 돌아가기" attach the windows only once the settings screen is out of the way (M-6).
    try {
      OverlayService.dismissTipIfShown(this)
      OverlayService.flushDeferredShow(this)
    } catch (error: Throwable) {
      android.util.Log.e("JuqOverlay", "onStop", error)
    }
  }

  /**
   * Opens the overlay (or the settings screen) for this launch.
   *
   * v3.5.1: the whole launch path is wrapped, because an exception here runs before the first frame
   * and the user sees only the app closing itself. A failure now leaves the app screen visible — the
   * fallback UI with the permission button — instead of taking the process down.
   */
  private fun resolveOverlayLaunch(forceOverlay: Boolean) {
    try {
      // The module closes the app task through this reference (✕ on the bar and on the settings screen).
      OverlayModule.attachActivity(this)
      if (OverlayModule.consumeSettingsRequest()) {
        OverlayModule.notifyLaunchMode(OverlayModule.LAUNCH_MODE_SETTINGS)
        // Nothing of the overlay may stay on top of the settings screen.
        OverlayService.suspendIfRunning(this)
        return
      }
      if (!forceOverlay && OverlayModule.settingsScreenActive) {
        OverlayService.suspendIfRunning(this)
        return
      }
      OverlayModule.notifyLaunchMode(OverlayModule.LAUNCH_MODE_OVERLAY)
      if (!Settings.canDrawOverlays(this)) {
        // v3.5.4: 실행화면 삭제 — 오버레이를 띄울 수 없으면 곧바로 설정 화면을 열어 권한·사용팁을 안내한다.
        OverlayModule.notifyLaunchMode(OverlayModule.LAUNCH_MODE_SETTINGS)
        requestOverlayPermissionOnce()
        return
      }
      startProtractorOverlay()
      // v3.5.4: 실행 시 앱 화면이 먼저 보이지 않도록 즉시 뒤로 내려 오버레이만 유지한다.
      try {
        moveTaskToBack(true)
      } catch (error: Throwable) {
        android.util.Log.e("JuqOverlay", "moveTaskToBack", error)
      }
    } catch (error: Throwable) {
      android.util.Log.e("JuqOverlay", "resolveOverlayLaunch", error)
    }
  }

  private fun requestOverlayPermissionOnce() {
    if (overlayPermissionRequested) return
    overlayPermissionRequested = true
    try {
      startActivity(
        Intent(
          Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
          Uri.parse("package:" + packageName),
        ),
      )
    } catch (_: Throwable) {
    }
  }

  private fun startProtractorOverlay() {
    try {
      val serviceIntent = Intent(this, OverlayService::class.java)
        .setAction(OverlayService.ACTION_START)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        startForegroundService(serviceIntent)
      } else {
        startService(serviceIntent)
      }
    } catch (error: Throwable) {
      android.util.Log.e("JuqOverlay", "startProtractorOverlay", error)
    }
  }

  /**
   * v3.5.2: the app screen is hidden only after the overlay is really on screen.
   *
   * Until v3.5.1 this hid the app right after asking for the service, whatever happened next. If the
   * service stopped for any reason the user was left looking at the map with nothing on it - the app
   * had "just closed itself". Now the task moves back the moment the service reports the windows up
   * (the very next 250 ms tick in practice, and at once when the overlay was already running), and a
   * launch that could not show the overlay keeps the app in front together with the reason.
   */
  private fun hideAppWhenOverlayReady(attempt: Int) {
    if (isFinishing || isDestroyed) return
    if (OverlayService.isRunning) {
      try {
        moveTaskToBack(true)
      } catch (error: Throwable) {
        android.util.Log.e("JuqOverlay", "moveTaskToBack", error)
      }
      return
    }
    if (attempt >= 16) {
      notifyLaunchFailure()
      return
    }
    try {
      android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
        { hideAppWhenOverlayReady(attempt + 1) },
        250L,
      )
    } catch (error: Throwable) {
      android.util.Log.e("JuqOverlay", "hideAppWhenOverlayReady", error)
    }
  }

  /** Says out loud why the overlay is not up, so the app never vanishes without a word. */
  private fun notifyLaunchFailure() {
    val reason = OverlayService.lastError ?: "오버레이가 시작되지 않았습니다. 앱에서 다시 켜 주세요."
    try {
      android.widget.Toast.makeText(
        this,
        "오버레이를 켜지 못했습니다 — " + reason,
        android.widget.Toast.LENGTH_LONG,
      ).show()
    } catch (_: Throwable) {
    }
  }

  private var overlayPermissionRequested: Boolean = false
`;

// Release signing identity. The GitHub Actions workflow creates its own throwaway keystore
// (.github/workflows/android-apk.yml) and passes it through JUQ_KEYSTORE_PATH, which always wins
// over this one; the keystore below is what a plain local `expo prebuild && ./gradlew
// assembleRelease` uses, so the app is signed as "yudami" either way the build is started.
const RELEASE_KEYSTORE = {
  fileName: "juq-release.jks",
  storePassword: process.env.JUQ_KEYSTORE_PASSWORD || "juq360release",
  keyAlias: process.env.JUQ_KEY_ALIAS || "juq",
  distinguishedName: "CN=yudami, OU=Juq, O=yudami, L=Seoul, ST=Seoul, C=KR",
};

function androidPackage(config) {
  const pkg = config.android && config.android.package;
  if (!pkg) {
    throw new Error(
      "with-android-overlay: set android.package in app.config.ts before running expo prebuild.",
    );
  }
  return pkg;
}

function addPermission(manifest, name) {
  manifest["uses-permission"] = manifest["uses-permission"] || [];
  const exists = manifest["uses-permission"].some(
    (permission) => permission.$ && permission.$["android:name"] === name,
  );
  if (!exists) {
    manifest["uses-permission"].push({ $: { "android:name": name } });
  }
}

function withOverlayManifest(config) {
  return withAndroidManifest(config, (cfg) => {
    const manifest = cfg.modResults.manifest;
    PERMISSIONS.forEach((permission) => addPermission(manifest, permission));

    const application = manifest.application && manifest.application[0];
    if (!application) {
      throw new Error("with-android-overlay: AndroidManifest.xml has no <application> element.");
    }

    // Natural source/privacy hardening (v3.5.1): the overlay keeps its state in SharedPreferences,
    // which there is no reason to copy off the device with a backup, and the app never has to reach
    // a plain-http endpoint. Both are explicit so a future Expo default cannot silently flip them.
    application.$["android:allowBackup"] = "false";
    application.$["android:usesCleartextTraffic"] = "false";

    // Keep one MainActivity instance: re-launching the app reuses it and resumes on the overlay.
    application.activity = application.activity || [];
    const pkg = androidPackage(cfg);
    const mainActivity = application.activity.find((activity) => {
      const name = activity.$ && activity.$["android:name"];
      return name === ".MainActivity" || name === `${pkg}.MainActivity`;
    });
    if (!mainActivity) {
      throw new Error("with-android-overlay: AndroidManifest.xml has no MainActivity entry.");
    }
    mainActivity.$["android:launchMode"] = "singleTask";

    application.service = application.service || [];
    const serviceName = `${androidPackage(cfg)}.overlay.OverlayService`;
    const alreadyDeclared = application.service.some(
      (service) => service.$ && service.$["android:name"] === serviceName,
    );
    if (!alreadyDeclared) {
      application.service.push({
        $: {
          "android:name": serviceName,
          "android:exported": "false",
          "android:foregroundServiceType": "specialUse",
          "android:stopWithTask": "false",
        },
        property: [
          {
            $: {
              "android:name": "android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE",
              "android:value": "overlay_protractor",
            },
          },
        ],
      });
    }
    return cfg;
  });
}

function withOverlaySources(config) {
  return withDangerousMod(config, [
    "android",
    (cfg) => {
      const pkg = androidPackage(cfg);
      const projectRoot = cfg.modRequest.projectRoot;
      const javaRoot = path.join(
        projectRoot,
        "android",
        "app",
        "src",
        "main",
        "java",
        ...pkg.split("."),
      );
      const targetDir = path.join(javaRoot, "overlay");
      fs.mkdirSync(targetDir, { recursive: true });

      KOTLIN_FILES.forEach((file) => {
        const sourcePath = path.join(KOTLIN_DIR, file);
        const contents = fs.readFileSync(sourcePath, "utf8").split("__PACKAGE__").join(pkg);
        fs.writeFileSync(path.join(targetDir, file), contents, "utf8");
      });

      return cfg;
    },
  ]);
}

function withOverlayApplicationRegistration(config) {
  return withMainApplication(config, (cfg) => {
    const pkg = androidPackage(cfg);
    let contents = cfg.modResults.contents;
    if (contents.includes("OverlayPackage")) {
      return cfg;
    }
    if (!/^(package\s+\S+)/m.test(contents)) {
      throw new Error(
        "with-android-overlay: could not find the package declaration in MainApplication.kt.",
      );
    }
    contents = contents.replace(
      /^(package\s+\S+)/m,
      `$1\n\nimport ${pkg}.overlay.OverlayPackage`,
    );

    if (/PackageList\(this\)\.packages\.apply\s*\{/.test(contents)) {
      contents = contents.replace(
        /(PackageList\(this\)\.packages\.apply\s*\{)/,
        "$1\n              add(OverlayPackage())",
      );
    } else if (/packages\.add\(/.test(contents)) {
      contents = contents.replace(
        /(packages\.add\()/,
        "$1OverlayPackage(); add(",
      );
    } else if (contents.includes("PackageList(this).packages")) {
      contents = contents.replace(
        /(PackageList\(this\)\.packages)/,
        "$1 + listOf(OverlayPackage())",
      );
    } else {
      throw new Error(
        "with-android-overlay: could not find where MainApplication registers React packages.",
      );
    }

    cfg.modResults.contents = contents;
    return cfg;
  });
}

/**
 * Injects the "open on the overlay, settings only from ⚙️" launch behaviour into the generated
 * MainActivity. Only onResume() is overridden, so nothing depends on the exact onCreate body that
 * the Expo template generates.
 */
function withOverlayMainActivity(config) {
  return withMainActivity(config, (cfg) => {
    if (cfg.modResults.language !== "kt") {
      throw new Error(
        "with-android-overlay: MainActivity is not Kotlin; set android.kotlinVersion / use the Kotlin template.",
      );
    }
    const pkg = androidPackage(cfg);
    let contents = cfg.modResults.contents;
    if (contents.includes(MAIN_ACTIVITY_MARKER)) {
      return cfg;
    }

    const requiredImports = [
      "import android.content.Intent",
      "import android.net.Uri",
      "import android.os.Build",
      "import android.provider.Settings",
      `import ${pkg}.overlay.OverlayModule`,
      `import ${pkg}.overlay.OverlayService`,
    ].filter((line) => !contents.includes(line));

    if (requiredImports.length > 0) {
      if (!/^package\s+[^\n]+$/m.test(contents)) {
        throw new Error(
          "with-android-overlay: could not find the package declaration in MainActivity.kt.",
        );
      }
      contents = contents.replace(
        /^(package\s+[^\n]+)$/m,
        (line) => `${line}\n\n${requiredImports.join("\n")}`,
      );
    }

    const closingBrace = contents.lastIndexOf("}");
    if (closingBrace < 0) {
      throw new Error("with-android-overlay: MainActivity.kt has no closing brace.");
    }
    contents = contents.slice(0, closingBrace) + MAIN_ACTIVITY_SNIPPET + contents.slice(closingBrace);

    cfg.modResults.contents = contents;
    return cfg;
  });
}

function withOverlayLocalKeystore(config) {
  return withDangerousMod(config, [
    "android",
    (cfg) => {
      const appDir = path.join(cfg.modRequest.platformProjectRoot, "app");
      const target = path.join(appDir, RELEASE_KEYSTORE.fileName);
      if (fs.existsSync(target)) return cfg;
      try {
        fs.mkdirSync(appDir, { recursive: true });
        execFileSync(
          "keytool",
          [
            "-genkeypair",
            "-keystore",
            target,
            "-storetype",
            "PKCS12",
            "-alias",
            RELEASE_KEYSTORE.keyAlias,
            "-keyalg",
            "RSA",
            "-keysize",
            "2048",
            "-validity",
            "10000",
            "-storepass",
            RELEASE_KEYSTORE.storePassword,
            "-keypass",
            RELEASE_KEYSTORE.storePassword,
            "-dname",
            RELEASE_KEYSTORE.distinguishedName,
          ],
          { stdio: "ignore" },
        );
      } catch (error) {
        // Never fail prebuild over this: CI signs with its own keystore anyway.
        console.warn(
          `[with-android-overlay] 로컬 릴리스 키스토어를 만들지 못했습니다 (${error.message}).`,
        );
      }
      return cfg;
    },
  ]);
}

/**
 * Release APK size: store the native .so files compressed inside the APK instead of mapping them
 * uncompressed. expo-build-properties sets `expo.useLegacyPackaging`, and this block makes sure the
 * setting also reaches android/app/build.gradle directly.
 */
function withOverlayPackagingOptions(config) {
  return withAppBuildGradle(config, (cfg) => {
    let contents = cfg.modResults.contents;
    if (contents.includes("useLegacyPackaging")) return cfg;
    const isKotlin = cfg.modResults.language === "kotlin";
    const block = [
      "    packagingOptions {",
      "        jniLibs {",
      isKotlin ? "            useLegacyPackaging = true" : "            useLegacyPackaging true",
      "        }",
      "    }",
    ].join("\n");
    const androidIndex = contents.indexOf("android {");
    if (androidIndex < 0) {
      throw new Error(
        "with-android-overlay: could not find the android block in android/app/build.gradle.",
      );
    }
    const insertAt = contents.indexOf("\n", androidIndex) + 1;
    contents = contents.slice(0, insertAt) + block + "\n" + contents.slice(insertAt);
    cfg.modResults.contents = contents;
    return cfg;
  });
}

function withOverlayReleaseSigning(config) {
  return withAppBuildGradle(config, (cfg) => {
    const language = cfg.modResults.language;
    let contents = cfg.modResults.contents;

    if (language === "groovy") {
      if (!contents.includes("signingConfigs.release")) {
        const releaseBlock = [
          "signingConfigs {",
          "        release {",
          '            storeFile file(System.getenv("JUQ_KEYSTORE_PATH") ?: "juq-release.jks")',
          '            storePassword System.getenv("JUQ_KEYSTORE_PASSWORD") ?: "juq360release"',
          '            keyAlias System.getenv("JUQ_KEY_ALIAS") ?: "juq"',
          '            keyPassword System.getenv("JUQ_KEYSTORE_PASSWORD") ?: "juq360release"',
          // v3.5.1: v1 + v2 + v3 together, the same schemes the earlier releases were signed with,
          // so Android 13+ can verify with v3 and a verifier without v3 support still has v2/v1.
          "            enableV1Signing true",
          "            enableV2Signing true",
          "            enableV3Signing true",
          "        }",
          "        debug {",
        ].join("\n");
        contents = contents.replace("signingConfigs {\n        debug {", releaseBlock, 1);
      }
      const buildTypesIndex = contents.indexOf("buildTypes");
      const releaseIndex = buildTypesIndex >= 0 ? contents.indexOf("release {", buildTypesIndex) : -1;
      if (releaseIndex >= 0) {
        const head = contents.slice(0, releaseIndex);
        const tail = contents
          .slice(releaseIndex)
          .replace("signingConfig signingConfigs.debug", "signingConfig signingConfigs.release");
        contents = head + tail;
      }
    } else if (language === "kotlin") {
      if (!contents.includes('create("release")')) {
        const releaseBlock = [
          "signingConfigs {",
          '            create("release") {',
          '                storeFile = file(System.getenv("JUQ_KEYSTORE_PATH") ?: "juq-release.jks")',
          '                storePassword = System.getenv("JUQ_KEYSTORE_PASSWORD") ?: "juq360release"',
          '                keyAlias = System.getenv("JUQ_KEY_ALIAS") ?: "juq"',
          '                keyPassword = System.getenv("JUQ_KEYSTORE_PASSWORD") ?: "juq360release"',
          // v3.5.1: sign with v1 + v2 + v3 together.
          "                enableV1Signing = true",
          "                enableV2Signing = true",
          "                enableV3Signing = true",
          "            }",
          "            getByName(\"debug\") {",
        ].join("\n");
        contents = contents.replace('signingConfigs {\n            getByName("debug") {', releaseBlock, 1);
      }
      const buildTypesIndex = contents.indexOf("buildTypes");
      const releaseIndex = buildTypesIndex >= 0 ? contents.indexOf("release {", buildTypesIndex) : -1;
      if (releaseIndex >= 0) {
        const head = contents.slice(0, releaseIndex);
        const tail = contents
          .slice(releaseIndex)
          .replace(
            'signingConfig = signingConfigs.getByName("debug")',
            'signingConfig = signingConfigs.getByName("release")',
          );
        contents = head + tail;
      }
    }

    if (!contents.includes("signingConfigs.release") && !contents.includes('getByName("release")')) {
      throw new Error(
        "with-android-overlay: could not add the release signing config to android/app/build.gradle.",
      );
    }

    cfg.modResults.contents = contents;
    return cfg;
  });
}

function withOverlayGradleProperties(config) {
  return withGradleProperties(config, (cfg) => {
    const properties = (cfg.modResults || []).filter(
      (item) => !(item.type === "property" && item.key === "org.gradle.jvmargs"),
    );
    properties.push({
      type: "property",
      key: "org.gradle.jvmargs",
      value: "-Xmx4096m -XX:MaxMetaspaceSize=1024m -Dfile.encoding=UTF-8",
    });
    // The CI workflow appends a line to gradle.properties after prebuild. Keep a comment as the
    // last entry so that append cannot corrupt the previous value (a missing trailing newline
    // would otherwise merge both lines and crash the Expo root project plugin).
    properties.push({
      type: "comment",
      value: "juq: keep this comment last, the CI workflow appends gradle properties after prebuild",
    });
    cfg.modResults = properties;
    return cfg;
  });
}

module.exports = function withAndroidOverlay(config) {
  config = withOverlayManifest(config);
  config = withOverlaySources(config);
  config = withOverlayApplicationRegistration(config);
  config = withOverlayMainActivity(config);
  config = withOverlayPackagingOptions(config);
  config = withOverlayReleaseSigning(config);
  config = withOverlayLocalKeystore(config);
  config = withOverlayGradleProperties(config);
  return config;
};
