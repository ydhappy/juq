import {
  NativeEventEmitter,
  NativeModules,
  PermissionsAndroid,
  Platform,
  type EventSubscription,
} from "react-native";

export type OverlayState = {
  /** The native Android overlay module exists in this build. */
  supported: boolean;
  /** "다른 앱 위에 표시" special permission is granted. */
  permission: boolean;
  running: boolean;
  locked: boolean;
  /** The overlay windows are hidden while the app's settings screen is in front. */
  suspended: boolean;
  /** The 120° guide is always on in v3; kept for callers that still read it. */
  sectors: boolean;
  /** Angles currently pinned in the system overlay, oldest slot first. */
  angles: number[];
  /** All three slots: number for a slot that is on, null for a slot that is off. */
  slots: (number | null)[];
  /** 0·1·2 for the selected slot, -1 when none is selected. */
  activeSlot: number;
  /**
   * Why the last attempt to show the overlay failed (v3.5.2), or null when there was none. Shown on
   * the app screen so the reason is visible even when notifications are switched off.
   */
  lastError: string | null;
};

/** What the native 360° overlay draws with. */
export type OverlaySettings = {
  /** "#RRGGBB" — one colour for ring, ticks, numbers, 120° guides and angle lines. */
  accentColor: string;
  /** Text scale, 1 – 2. */
  textScale: number;
};

/** "settings" when the app was opened from the overlay's ⚙️, otherwise "overlay". */
export type OverlayLaunchMode = "overlay" | "settings";

export const DEFAULT_OVERLAY_SETTINGS: OverlaySettings = {
  accentColor: "#F7FAFC",
  textScale: 1,
};

export const MIN_TEXT_SCALE = 1;
export const MAX_TEXT_SCALE = 2;

type NativeOverlayPayload = {
  running?: boolean;
  locked?: boolean;
  sectors?: boolean;
  permission?: boolean;
  /** "45.2|165.0" — active readings joined by a pipe. */
  angles?: string;
  /** "45.2|_|165.0" — all three slots, "_" for a slot that is off. */
  slots?: string;
  activeSlot?: number;
  suspended?: boolean;
  lastError?: string | null;
};

type NativeOverlayModule = {
  hasPermission: () => Promise<boolean>;
  requestPermission: () => Promise<boolean>;
  startOverlay: () => Promise<boolean>;
  pauseOverlay?: () => Promise<boolean>;
  stopOverlay: () => Promise<boolean>;
  exitApp?: () => Promise<boolean>;
  isRunning: () => Promise<NativeOverlayPayload>;
  setLocked?: (locked: boolean) => Promise<boolean>;
  clearAngles?: () => Promise<boolean>;
  getSettings?: () => Promise<{ accentColor?: string; textScale?: number; tipsDismissed?: boolean }>;
  setSettings?: (accentColor: string, textScale: number) => Promise<boolean>;
  showTips?: () => Promise<boolean>;
  moveTaskToBack?: () => Promise<boolean>;
  consumeLaunchMode?: () => Promise<string>;
};

function parseAngles(raw: unknown): number[] {
  if (typeof raw !== "string" || raw.length === 0) return [];
  return raw
    .split("|")
    .map((value) => Number.parseFloat(value))
    .filter((value) => Number.isFinite(value));
}

function parseSlots(raw: unknown): (number | null)[] {
  if (typeof raw !== "string") return [null, null, null];
  const slots = raw.split("|").slice(0, 3).map((value) => {
    const parsed = Number.parseFloat(value);
    return Number.isFinite(parsed) ? parsed : null;
  });
  while (slots.length < 3) slots.push(null);
  return slots;
}

const nativeOverlay = NativeModules.OverlayModule as NativeOverlayModule | undefined;

/** True only in a native Android build that contains OverlayModule (APK / dev build), not Expo Go. */
export const isNativeOverlaySupported = Platform.OS === "android" && Boolean(nativeOverlay);

export const IDLE_OVERLAY_STATE: OverlayState = {
  supported: false,
  permission: false,
  running: false,
  locked: false,
  suspended: false,
  sectors: true,
  angles: [],
  slots: [null, null, null],
  activeSlot: -1,
  lastError: null,
};

function supportedIdle(): OverlayState {
  return { ...IDLE_OVERLAY_STATE, supported: isNativeOverlaySupported };
}

export async function getOverlayState(): Promise<OverlayState> {
  if (!nativeOverlay) return supportedIdle();
  try {
    const [permission, running] = await Promise.all([
      nativeOverlay.hasPermission(),
      nativeOverlay.isRunning(),
    ]);
    return {
      supported: true,
      permission: Boolean(permission),
      running: Boolean(running?.running),
      locked: Boolean(running?.locked),
      suspended: Boolean(running?.suspended),
      sectors: true,
      angles: parseAngles(running?.angles),
      slots: parseSlots(running?.slots),
      activeSlot: typeof running?.activeSlot === "number" ? running.activeSlot : -1,
      lastError: typeof running?.lastError === "string" && running.lastError.length > 0 ? running.lastError : null,
    };
  } catch {
    return supportedIdle();
  }
}

/** Opens the Android "다른 앱 위에 표시" settings screen for this app. */
export async function requestOverlayPermission(): Promise<boolean> {
  if (!nativeOverlay) return false;
  try {
    return await nativeOverlay.requestPermission();
  } catch {
    return false;
  }
}

export async function startSystemOverlay(): Promise<boolean> {
  if (!nativeOverlay) return false;
  try {
    return await nativeOverlay.startOverlay();
  } catch {
    return false;
  }
}

/**
 * Asks once for the Android 13+ notification permission (v3.5, M-8). The foreground service keeps
 * running without it — only its persistent notification, with the "오버레이 끄기" action, would be
 * hidden — so a refusal never blocks the overlay.
 */
export async function ensureNotificationPermission(): Promise<boolean> {
  if (Platform.OS !== "android") return true;
  const apiLevel = typeof Platform.Version === "number" ? Platform.Version : Number.parseInt(String(Platform.Version), 10);
  if (!Number.isFinite(apiLevel) || apiLevel < 33) return true;
  try {
    const granted = await PermissionsAndroid.check(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    if (granted) return true;
    const asked = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    return asked === PermissionsAndroid.RESULTS.GRANTED;
  } catch {
    // A build without the declaration, or a device that answers late: the overlay still works.
    return false;
  }
}

export async function stopSystemOverlay(): Promise<boolean> {
  if (!nativeOverlay) return false;
  try {
    return await nativeOverlay.stopOverlay();
  } catch {
    return false;
  }
}

/**
 * Takes the windows off the screen while the settings screen is in front, keeping the service and
 * the measured angles so they come back untouched when the settings screen closes.
 */
export async function pauseSystemOverlay(): Promise<boolean> {
  if (!nativeOverlay?.pauseOverlay) return false;
  try {
    return await nativeOverlay.pauseOverlay();
  } catch {
    return false;
  }
}

/** Settings screen ✕: stop the overlay and close the app task completely. */
export async function exitApp(): Promise<boolean> {
  if (!nativeOverlay?.exitApp) return false;
  try {
    return await nativeOverlay.exitApp();
  } catch {
    return false;
  }
}

export async function setSystemOverlayLocked(locked: boolean): Promise<boolean> {
  if (!nativeOverlay?.setLocked) return false;
  try {
    return await nativeOverlay.setLocked(locked);
  } catch {
    return false;
  }
}

export async function clearSystemOverlayAngles(): Promise<boolean> {
  if (!nativeOverlay?.clearAngles) return false;
  try {
    return await nativeOverlay.clearAngles();
  } catch {
    return false;
  }
}

/** Colour and text scale of the native overlay, read from SharedPreferences. */
export async function getOverlaySettings(): Promise<OverlaySettings> {
  if (!nativeOverlay?.getSettings) return DEFAULT_OVERLAY_SETTINGS;
  try {
    const stored = await nativeOverlay.getSettings();
    const accentColor = typeof stored?.accentColor === "string" && stored.accentColor.length > 0
      ? stored.accentColor
      : DEFAULT_OVERLAY_SETTINGS.accentColor;
    const textScale = typeof stored?.textScale === "number" && Number.isFinite(stored.textScale)
      ? Math.min(MAX_TEXT_SCALE, Math.max(MIN_TEXT_SCALE, stored.textScale))
      : DEFAULT_OVERLAY_SETTINGS.textScale;
    return { accentColor, textScale };
  } catch {
    return DEFAULT_OVERLAY_SETTINGS;
  }
}

/**
 * Saves colour and text scale and pushes them into the running overlay, so the change is visible
 * on top of the map right away. The scale is clamped to 1 – 2 here as well as in native code, so an
 * old stored value can never push the overlay outside the range the settings screen offers.
 */
export async function setOverlaySettings(settings: OverlaySettings): Promise<boolean> {
  if (!nativeOverlay?.setSettings) return false;
  const textScale = Math.min(MAX_TEXT_SCALE, Math.max(MIN_TEXT_SCALE, settings.textScale));
  try {
    return await nativeOverlay.setSettings(settings.accentColor, textScale);
  } catch {
    return false;
  }
}

/**
 * Settings screen "사용 팁 다시 보기": asks the running overlay to show the tip right away; the card
 * opens with the saved "다시 보지 않기" state. Resolves true when the tip was put on screen, false
 * when the overlay is off and the tip will appear on the next overlay start instead.
 */
export async function showOverlayTips(): Promise<boolean> {
  if (!nativeOverlay?.showTips) return false;
  try {
    return await nativeOverlay.showTips();
  } catch {
    return false;
  }
}

/** Leaves the settings screen so only the overlay stays on screen. */
export async function moveTaskToBack(): Promise<boolean> {
  if (!nativeOverlay?.moveTaskToBack) return false;
  try {
    return await nativeOverlay.moveTaskToBack();
  } catch {
    return false;
  }
}

/** "settings" on a cold start that came from the overlay's ⚙️. */
export async function consumeLaunchMode(): Promise<OverlayLaunchMode> {
  if (!nativeOverlay?.consumeLaunchMode) return "overlay";
  try {
    const mode = await nativeOverlay.consumeLaunchMode();
    return mode === "settings" ? "settings" : "overlay";
  } catch {
    return "overlay";
  }
}

/** Fires when ⚙️ is pressed on the overlay while the app is already running. */
export function subscribeLaunchMode(
  listener: (mode: OverlayLaunchMode) => void,
): EventSubscription | null {
  if (!nativeOverlay) return null;
  try {
    const emitter = new NativeEventEmitter(nativeOverlay as never);
    return emitter.addListener("OverlayLaunchMode", (payload: { mode?: string }) => {
      listener(payload?.mode === "settings" ? "settings" : "overlay");
    });
  } catch {
    return null;
  }
}

/** Subscribes to lock / running / reading changes pushed by the Android service. */
export function subscribeOverlayState(
  listener: (state: Partial<OverlayState>) => void,
): EventSubscription | null {
  if (!nativeOverlay) return null;
  try {
    const emitter = new NativeEventEmitter(nativeOverlay as never);
    return emitter.addListener("OverlayStateChanged", (payload: NativeOverlayPayload) => {
      const next: Partial<OverlayState> = { supported: true };
      if (typeof payload?.permission === "boolean") next.permission = payload.permission;
      if (typeof payload?.running === "boolean") next.running = payload.running;
      if (typeof payload?.locked === "boolean") next.locked = payload.locked;
      if (typeof payload?.suspended === "boolean") next.suspended = payload.suspended;
      if (typeof payload?.angles === "string") next.angles = parseAngles(payload.angles);
      if (typeof payload?.slots === "string") next.slots = parseSlots(payload.slots);
      if (typeof payload?.activeSlot === "number") next.activeSlot = payload.activeSlot;
      listener(next);
    });
  } catch {
    return null;
  }
}
