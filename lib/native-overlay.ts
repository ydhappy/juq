import { NativeEventEmitter, NativeModules, Platform, type EventSubscription } from "react-native";

export type OverlayState = {
  /** The native Android overlay module exists in this build. */
  supported: boolean;
  /** "다른 앱 위에 표시" special permission is granted. */
  permission: boolean;
  running: boolean;
  locked: boolean;
  sectors: boolean;
  /** Angles currently pinned in the system overlay, oldest slot first. */
  angles: number[];
};

type NativeOverlayPayload = {
  running?: boolean;
  locked?: boolean;
  sectors?: boolean;
  permission?: boolean;
  /** "45.2|165.0" — active readings joined by a pipe. */
  angles?: string;
};

type NativeOverlayModule = {
  hasPermission: () => Promise<boolean>;
  requestPermission: () => Promise<boolean>;
  startOverlay: () => Promise<boolean>;
  stopOverlay: () => Promise<boolean>;
  isRunning: () => Promise<NativeOverlayPayload>;
  setLocked?: (locked: boolean) => Promise<boolean>;
  setSectors?: (enabled: boolean) => Promise<boolean>;
  clearAngles?: () => Promise<boolean>;
};

function parseAngles(raw: unknown): number[] {
  if (typeof raw !== "string" || raw.length === 0) return [];
  return raw
    .split("|")
    .map((value) => Number.parseFloat(value))
    .filter((value) => Number.isFinite(value));
}

const nativeOverlay = NativeModules.OverlayModule as NativeOverlayModule | undefined;

/** True only in a native Android build that contains OverlayModule (APK / dev build), not Expo Go. */
export const isNativeOverlaySupported = Platform.OS === "android" && Boolean(nativeOverlay);

export const IDLE_OVERLAY_STATE: OverlayState = {
  supported: false,
  permission: false,
  running: false,
  locked: false,
  sectors: false,
  angles: [],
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
      sectors: Boolean(running?.sectors),
      angles: parseAngles(running?.angles),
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

export async function stopSystemOverlay(): Promise<boolean> {
  if (!nativeOverlay) return false;
  try {
    return await nativeOverlay.stopOverlay();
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

export async function setSystemOverlaySectors(enabled: boolean): Promise<boolean> {
  if (!nativeOverlay?.setSectors) return false;
  try {
    return await nativeOverlay.setSectors(enabled);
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

/** Subscribes to lock / sector / running / reading changes pushed by the Android service. */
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
      if (typeof payload?.sectors === "boolean") next.sectors = payload.sectors;
      if (typeof payload?.angles === "string") next.angles = parseAngles(payload.angles);
      listener(next);
    });
  } catch {
    return null;
  }
}
