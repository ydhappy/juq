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
  withMainApplication,
} = configPlugins;

const PERMISSIONS = [
  "android.permission.SYSTEM_ALERT_WINDOW",
  "android.permission.FOREGROUND_SERVICE",
  "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
  "android.permission.POST_NOTIFICATIONS",
];

const KOTLIN_DIR = path.join(__dirname, "android-overlay", "kotlin");
const KOTLIN_FILES = ["OverlayView.kt", "OverlayService.kt", "OverlayModule.kt", "OverlayPackage.kt"];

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
  config = withOverlayReleaseSigning(config);
  config = withOverlayLocalKeystore(config);
  config = withOverlayGradleProperties(config);
  return config;
};
