const fs = require("node:fs");
const path = require("node:path");

let configPlugins;
try {
  configPlugins = require("@expo/config-plugins");
} catch (error) {
  configPlugins = require("expo/config-plugins");
}

const { withAndroidManifest, withDangerousMod, withMainApplication } = configPlugins;

const PERMISSIONS = [
  "android.permission.SYSTEM_ALERT_WINDOW",
  "android.permission.FOREGROUND_SERVICE",
  "android.permission.FOREGROUND_SERVICE_SPECIAL_USE",
  "android.permission.POST_NOTIFICATIONS",
];

const KOTLIN_DIR = path.join(__dirname, "android-overlay", "kotlin");
const KOTLIN_FILES = ["OverlayView.kt", "OverlayService.kt", "OverlayModule.kt", "OverlayPackage.kt"];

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

module.exports = function withAndroidOverlay(config) {
  config = withOverlayManifest(config);
  config = withOverlaySources(config);
  config = withOverlayApplicationRegistration(config);
  return config;
};
