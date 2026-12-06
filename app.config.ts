// Load environment variables with proper priority (system > .env)
import "./scripts/load-env.js";
import type { ExpoConfig } from "expo/config";

// Bundle ID format: space.manus.<project_name_dots>.<timestamp>
// e.g., "my-app" created at 2024-01-15 10:30:45 -> "space.manus.my.app.t20240115103045"
// Bundle ID can only contain letters, numbers, and dots
// Android requires each dot-separated segment to start with a letter
const rawBundleId = "com.app.juq";
const bundleId =
  rawBundleId
    .replace(/[-_]/g, ".") // Replace hyphens/underscores with dots
    .replace(/[^a-zA-Z0-9.]/g, "") // Remove invalid chars
    .replace(/\.+/g, ".") // Collapse consecutive dots
    .replace(/^\.+|\.+$/g, "") // Trim leading/trailing dots
    .toLowerCase()
    .split(".")
    .map((segment) => {
      // Android requires each segment to start with a letter
      // Prefix with 'x' if segment starts with a digit
      return /^[a-zA-Z]/.test(segment) ? segment : "x" + segment;
    })
    .join(".") || "space.manus.app";
// Extract timestamp from bundle ID and prefix with "manus" for deep link scheme
// e.g., "space.manus.my.app.t20240115103045" -> "manus20240115103045"
const timestamp = bundleId.split(".").pop()?.replace(/^t/, "") ?? "";
const schemeFromBundleId = `manus${timestamp}`;

const env = {
  // App branding - update these values directly (do not use env vars)
  appName: "360도",
  appSlug: "juq",
  // S3 URL of the app logo - set this to the URL returned by generate_image when creating custom logo
  // Leave empty to use the default icon from assets/images/icon.png
  logoUrl: "/manus-storage/juq-360-icon_cecc24d7.png",
  scheme: schemeFromBundleId,
  iosBundleId: bundleId,
  androidPackage: bundleId,
};

const config: ExpoConfig = {
  name: env.appName,
  slug: env.appSlug,
  version: "3.6.5",
  orientation: "portrait",
  icon: "./assets/images/icon.png",
  scheme: env.scheme,
  userInterfaceStyle: "automatic",
  newArchEnabled: true,
  ios: {
    supportsTablet: true,
    bundleIdentifier: env.iosBundleId,
    "infoPlist": {
        "ITSAppUsesNonExemptEncryption": false
      }
  },
  android: {
    adaptiveIcon: {
      backgroundColor: "#E6F4FE",
      foregroundImage: "./assets/images/android-icon-foreground.png",
      backgroundImage: "./assets/images/android-icon-background.png",
      monochromeImage: "./assets/images/android-icon-monochrome.png",
    },
    edgeToEdgeEnabled: true,
    predictiveBackGestureEnabled: false,
    package: env.androidPackage,
    // CI passes GITHUB_RUN_NUMBER + 100 so every release outranks the previous one. A local build
    // can set JUQ_VERSION_CODE to build on top of the released APK instead of falling back to 101
    // (v3.5, G-11).
    versionCode: process.env.JUQ_VERSION_CODE
      ? Math.max(Number(process.env.JUQ_VERSION_CODE), 100)
      : Math.max(Number(process.env.GITHUB_RUN_NUMBER || 1) + 100, 100),
    permissions: ["SYSTEM_ALERT_WINDOW"],
  },
  web: {
    bundler: "metro",
    output: "static",
    favicon: "./assets/images/favicon.png",
  },
  plugins: [
    "expo-router",
    [
      "expo-media-library",
      {
        photosPermission: "Allow $(PRODUCT_NAME) to save protractor captures to your photo library.",
        savePhotosPermission: "Allow $(PRODUCT_NAME) to save protractor captures to your photo library.",
        isAccessMediaLocationEnabled: false,
      },
    ],
    [
      "expo-splash-screen",
      {
        image: "./assets/images/splash-icon.png",
        imageWidth: 200,
        resizeMode: "contain",
        backgroundColor: "#0D1B2A",
        dark: {
          backgroundColor: "#000000",
        },
      },
    ],
    [
      "expo-build-properties",
      {
        android: {
          // Android 13(API 33)+ 만 지원하고 arm64 기기만 담아 APK를 가볍게 유지한다.
          buildArchs: ["arm64-v8a"],
          minSdkVersion: 33,
          // R8 코드 축소 + 리소스 축소 (릴리스 APK 용량 감소).
          enableMinifyInReleaseBuilds: true,
          enableShrinkResourcesInReleaseBuilds: true,
          // .so 파일을 무압축 저장하지 않고 APK 안에서 압축한다.
          useLegacyPackaging: true,
          // R8이 리플렉션으로 호출되는 RN 브리지·오버레이 클래스를 지우거나 이름을 바꾸지 않게 한다.
          extraProguardRules: [
            "# 360도: R8/리소스 축소에서 네이티브 브리지와 오버레이가 살아남게 한다.",
            "-keep class com.app.juq.** { *; }",
            "-keepclassmembers class * { @com.facebook.react.bridge.ReactMethod <methods>; }",
            "-keep class com.facebook.hermes.unicode.** { *; }",
            "-keep class com.facebook.jni.** { *; }",
            "-dontwarn com.facebook.hermes.**",
          ].join("\n"),
        },
      },
    ],
    "./plugins/with-android-overlay",
  ],
  experiments: {
    typedRoutes: true,
    reactCompiler: true,
  },
};

export default config;
