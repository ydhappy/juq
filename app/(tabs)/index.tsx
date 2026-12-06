import * as MediaLibrary from "expo-media-library";
import * as IntentLauncher from "expo-intent-launcher";
import { useRouter } from "expo-router";
import { StatusBar } from "expo-status-bar";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Alert, AppState, BackHandler, Modal, PanResponder, Platform, Pressable, StyleSheet, Text, TextInput, useWindowDimensions, View } from "react-native";
import { captureRef } from "react-native-view-shot";

import { AnnotationLayer, type Mark, type MarkKind } from "@/components/annotation-layer";
import { ProtractorOverlay, READING_COLORS } from "@/components/protractor-overlay";
import { ScreenContainer } from "@/components/screen-container";
import {
  IDLE_OVERLAY_STATE,
  clearSystemOverlayAngles,
  ensureNotificationPermission,
  getOverlayState,
  isNativeOverlaySupported,
  requestOverlayPermission,
  setSystemOverlayLocked,
  startSystemOverlay,
  stopSystemOverlay,
  subscribeOverlayState,
  type OverlayState,
} from "@/lib/native-overlay";
import { clampNumber, formatReadingLabel, scaleFromPinch, snapMeasuredAngle, workspacePointToAngle } from "@/lib/protractor-math";

type Center = { x: number; y: number };
type MenuMode = "tools" | "note" | null;
type ReadingSlots = (number | null)[];

const INK = "#0D1B2A";
const PAPER = "#F7FAFC";
const LONG_PRESS_MS = 430;
const ANDROID_PACKAGE = "com.app.juq";
const MAX_READINGS = 3;
const EMPTY_SLOTS: ReadingSlots = [null, null, null];

function touchDistance(touches: readonly { pageX: number; pageY: number }[]) {
  if (touches.length < 2) return 0;
  const [first, second] = touches;
  return Math.hypot(first.pageX - second.pageX, first.pageY - second.pageY);
}

export default function HomeScreen() {
  const router = useRouter();
  const { width, height } = useWindowDimensions();
  const workspaceSize = Math.max(290, Math.min(width - 24, height - 300, 560));
  const [scale, setScale] = useState(0.92);
  const [center, setCenter] = useState<Center>({ x: workspaceSize / 2, y: workspaceSize / 2 });
  const [angles, setAngles] = useState<ReadingSlots>(EMPTY_SLOTS);
  const [latestAngle, setLatestAngle] = useState<number | null>(null);
  const [snapStep, setSnapStep] = useState(5);
  const [overlayVisible, setOverlayVisible] = useState(true);
  const [overlayLocked, setOverlayLocked] = useState(false);
  const [menuMode, setMenuMode] = useState<MenuMode>(null);
  const [menuPoint, setMenuPoint] = useState<Center>({ x: workspaceSize / 2, y: workspaceSize / 2 });
  const [noteText, setNoteText] = useState("");
  const [marks, setMarks] = useState<Mark[]>([]);
  const [isSavingCapture, setIsSavingCapture] = useState(false);
  const [captureNotice, setCaptureNotice] = useState<string | null>(null);
  const [overlayPermissionFlowOpened, setOverlayPermissionFlowOpened] = useState(false);
  const [systemOverlay, setSystemOverlay] = useState<OverlayState>(() => ({ ...IDLE_OVERLAY_STATE, supported: isNativeOverlaySupported }));
  const [systemOverlayBusy, setSystemOverlayBusy] = useState(false);
  const moveOrigin = useRef<Center>(center);
  const pinchOriginScale = useRef(scale);
  const gestureStart = useRef<Center>({ x: 0, y: 0 });
  const longPressTimer = useRef<ReturnType<typeof setTimeout> | null>(null);
  const didLongPress = useRef(false);
  const didMove = useRef(false);
  const didPinch = useRef(false);
  const pinchStartDistance = useRef(0);
  const nextReadingSlot = useRef(0);
  const autoForegroundBusy = useRef(false);
  const workspaceRef = useRef<View>(null);
  const protractorSize = workspaceSize * scale;
  const activeReadingCount = angles.filter((angle) => angle !== null).length;
  const centerForWorkspace = useMemo(
    () => ({
      x: clampNumber(center.x, protractorSize * 0.24, workspaceSize - protractorSize * 0.24),
      y: clampNumber(center.y, protractorSize * 0.24, workspaceSize - protractorSize * 0.24),
    }),
    [center, protractorSize, workspaceSize],
  );

  const refreshSystemOverlay = useCallback(async () => {
    setSystemOverlay(await getOverlayState());
  }, []);

  const pinAngle = useCallback((angle: number) => {
    const slot = nextReadingSlot.current;
    setAngles((current) => {
      const next = [...current];
      next[slot] = angle;
      return next;
    });
    nextReadingSlot.current = (slot + 1) % MAX_READINGS;
    setLatestAngle(angle);
  }, []);

  const clearAllAngles = useCallback(() => {
    setAngles(EMPTY_SLOTS);
    nextReadingSlot.current = 0;
    setLatestAngle(null);
  }, []);

  const clearAngleSlot = useCallback((slot: number) => {
    if (angles[slot] === null) return;
    const next = [...angles];
    next[slot] = null;
    setAngles(next);
    const remaining = next.filter((value): value is number => value !== null);
    setLatestAngle(remaining.length > 0 ? remaining[remaining.length - 1] : null);
    nextReadingSlot.current = 0;
  }, [angles]);

  useEffect(() => {
    if (!isNativeOverlaySupported) return;
    // v3.5 (M-8): ask once for the Android 13+ notification permission, which the persistent
    // overlay notification (and its 오버레이 끄기 action) needs. A refusal changes nothing else.
    void ensureNotificationPermission();
  }, []);

  useEffect(() => {
    if (!isNativeOverlaySupported) return;
    void refreshSystemOverlay();
    const subscription = subscribeOverlayState((partial) => {
      setSystemOverlay((current) => ({ ...current, ...partial, supported: true }));
    });
    const interval = setInterval(() => {
      void refreshSystemOverlay();
    }, 2500);
    return () => {
      subscription?.remove();
      clearInterval(interval);
    };
  }, [refreshSystemOverlay]);

  const handleSystemPermissionRequest = useCallback(async () => {
    const opened = await requestOverlayPermission();
    setOverlayPermissionFlowOpened(opened);
    await refreshSystemOverlay();
  }, [refreshSystemOverlay]);

  /**
   * Runs on launch and every time the app comes back to the foreground: if the overlay permission is
   * granted and the service is not running yet, start it. The native MainActivity owns the launch
   * flow (auto permission screen, hiding the app screen), so this only keeps state in sync.
   *
   * A suspended overlay means the settings screen is in front: it must stay hidden there, so this
   * never wakes it up.
   */
  const syncOverlayOnForeground = useCallback(async () => {
    if (!isNativeOverlaySupported || autoForegroundBusy.current) return;
    autoForegroundBusy.current = true;
    try {
      const state = await getOverlayState();
      setSystemOverlay(state);
      if (state.running || state.suspended) return;
      if (state.permission) {
        const started = await startSystemOverlay();
        if (started) {
          await new Promise<void>((resolve) => {
            setTimeout(() => resolve(), 320);
          });
          setSystemOverlay(await getOverlayState());
        }
      }
    } finally {
      autoForegroundBusy.current = false;
    }
  }, []);

  useEffect(() => {
    if (!isNativeOverlaySupported) return;
    void syncOverlayOnForeground();
    const appStateSubscription = AppState.addEventListener("change", (nextState) => {
      if (nextState === "active") void syncOverlayOnForeground();
    });
    return () => appStateSubscription.remove();
  }, [syncOverlayOnForeground]);

  const handleSystemOverlayToggle = useCallback(async () => {
    if (!isNativeOverlaySupported || systemOverlayBusy) return;
    setSystemOverlayBusy(true);
    try {
      if (systemOverlay.running) {
        await stopSystemOverlay();
      } else if (!systemOverlay.permission) {
        await handleSystemPermissionRequest();
      } else {
        const started = await startSystemOverlay();
        if (!started) {
          Alert.alert("오버레이를 켤 수 없습니다", "Android 설정에서 360도의 ‘다른 앱 위에 표시’ 권한을 허용한 뒤 다시 시도해 주세요.");
        } else {
          // The notification is optional, but asking here keeps the "오버레이 끄기" action available.
          void ensureNotificationPermission();
        }
        await new Promise<void>((resolve) => {
          setTimeout(() => resolve(), 350);
        });
      }
    } finally {
      setSystemOverlayBusy(false);
      await refreshSystemOverlay();
    }
  }, [handleSystemPermissionRequest, refreshSystemOverlay, systemOverlay.permission, systemOverlay.running, systemOverlayBusy]);

  const handleClearSystemAngles = useCallback(async () => {
    await clearSystemOverlayAngles();
    await refreshSystemOverlay();
  }, [refreshSystemOverlay]);

  const toggleOverlayLock = useCallback(async () => {
    const nextLocked = !overlayLocked;
    setOverlayLocked(nextLocked);
    setMenuMode(null);
    if (systemOverlay.running) {
      await setSystemOverlayLocked(nextLocked);
      await refreshSystemOverlay();
    }
  }, [overlayLocked, refreshSystemOverlay, systemOverlay.running]);

  const clearLongPress = () => {
    if (longPressTimer.current) {
      clearTimeout(longPressTimer.current);
      longPressTimer.current = null;
    }
  };

  const measureAtWorkspacePoint = useCallback((x: number, y: number) => {
    // v3.5 (G-9): a locked overlay must not react to taps in the preview either.
    if (!overlayVisible || overlayLocked) return;
    pinAngle(snapMeasuredAngle(workspacePointToAngle(x, y, centerForWorkspace.x, centerForWorkspace.y), snapStep));
  }, [centerForWorkspace.x, centerForWorkspace.y, overlayLocked, overlayVisible, pinAngle, snapStep]);

  const showMenuAt = useCallback((x: number, y: number) => {
    setMenuPoint({ x: clampNumber(x, 10, workspaceSize - 10), y: clampNumber(y, 10, workspaceSize - 10) });
    setMenuMode("tools");
  }, [workspaceSize]);

  const workspacePanResponder = useMemo(
    () =>
      PanResponder.create({
        onStartShouldSetPanResponder: () => true,
        onMoveShouldSetPanResponder: () => true,
        onPanResponderGrant: (event) => {
          const firstTouch = event.nativeEvent.touches[0];
          gestureStart.current = { x: event.nativeEvent.locationX, y: event.nativeEvent.locationY };
          didLongPress.current = false;
          didMove.current = false;
          didPinch.current = false;
          const initialDistance = touchDistance(event.nativeEvent.touches);
          pinchStartDistance.current = initialDistance;
          if (initialDistance > 0) {
            didPinch.current = true;
            pinchOriginScale.current = scale;
            return;
          }
          clearLongPress();
          longPressTimer.current = setTimeout(() => {
            if (!didMove.current && !didPinch.current) {
              didLongPress.current = true;
              showMenuAt(gestureStart.current.x, gestureStart.current.y);
            }
          }, LONG_PRESS_MS);
          if (!firstTouch) clearLongPress();
        },
        onPanResponderMove: (event, gesture) => {
          const currentDistance = touchDistance(event.nativeEvent.touches);
          if (currentDistance > 0) {
            clearLongPress();
            didPinch.current = true;
            if (overlayLocked) return;
            if (pinchStartDistance.current === 0) {
              pinchStartDistance.current = currentDistance;
              pinchOriginScale.current = scale;
              return;
            }
            setScale(scaleFromPinch(pinchOriginScale.current, pinchStartDistance.current, currentDistance));
            return;
          }
          if (Math.abs(gesture.dx) > 5 || Math.abs(gesture.dy) > 5) {
            clearLongPress();
            if (!didMove.current && !overlayLocked) {
              didMove.current = true;
              moveOrigin.current = centerForWorkspace;
            }
          }
          if (didMove.current && overlayVisible && !overlayLocked) {
            setCenter({
              x: clampNumber(moveOrigin.current.x + gesture.dx, protractorSize * 0.24, workspaceSize - protractorSize * 0.24),
              y: clampNumber(moveOrigin.current.y + gesture.dy, protractorSize * 0.24, workspaceSize - protractorSize * 0.24),
            });
          }
        },
        onPanResponderRelease: (event, gesture) => {
          clearLongPress();
          if (!didLongPress.current && !didMove.current && !didPinch.current && Math.abs(gesture.dx) < 5 && Math.abs(gesture.dy) < 5) {
            measureAtWorkspacePoint(event.nativeEvent.locationX, event.nativeEvent.locationY);
          }
          didMove.current = false;
          didPinch.current = false;
          pinchStartDistance.current = 0;
        },
        onPanResponderTerminate: () => {
          clearLongPress();
          didMove.current = false;
          didPinch.current = false;
          pinchStartDistance.current = 0;
        },
      }),
    [centerForWorkspace, measureAtWorkspacePoint, overlayLocked, overlayVisible, protractorSize, scale, showMenuAt, workspaceSize],
  );

  const addMark = (kind: MarkKind, text?: string) => {
    setMarks((current) => [...current, { id: `${Date.now()}-${Math.random().toString(16).slice(2)}`, kind, x: menuPoint.x, y: menuPoint.y, text }]);
    setMenuMode(null);
    setNoteText("");
  };

  const removeLastMark = () => {
    setMarks((current) => current.slice(0, -1));
    setMenuMode(null);
  };

  const clearMarks = () => {
    setMarks([]);
    setMenuMode(null);
  };

  const placeOverlayAtCenter = () => {
    setCenter({ x: workspaceSize / 2, y: workspaceSize / 2 });
    setOverlayVisible(true);
    setOverlayLocked(false);
    clearAllAngles();
    setMenuMode(null);
  };

  const resetWorkspace = () => {
    setCenter({ x: workspaceSize / 2, y: workspaceSize / 2 });
    setScale(0.92);
    setOverlayVisible(true);
    setOverlayLocked(false);
    clearAllAngles();
    setMarks([]);
    setMenuMode(null);
  };

  const removeOverlay = () => {
    setOverlayVisible(false);
    setOverlayLocked(false);
    clearAllAngles();
    setMenuMode(null);
  };

  const saveCapture = async () => {
    if (Platform.OS === "web") {
      setCaptureNotice("캡처 저장은 Android 또는 iOS 기기에서 지원됩니다.");
      Alert.alert("모바일 기기에서 지원", "캡처 저장은 Android 또는 iOS 기기에서 사용할 수 있습니다.");
      return;
    }
    if (!workspaceRef.current || isSavingCapture) return;
    setIsSavingCapture(true);
    setCaptureNotice("캡처를 저장하는 중입니다…");
    try {
      const permission = await MediaLibrary.requestPermissionsAsync();
      if (!permission.granted) {
        setCaptureNotice("사진 보관함 권한이 필요합니다.");
        Alert.alert("사진 권한 필요", "캡처 이미지를 기기에 저장하려면 사진 보관함 권한을 허용해 주세요.");
        return;
      }
      const uri = await captureRef(workspaceRef, { format: "png", quality: 1, result: "tmpfile" });
      await MediaLibrary.saveToLibraryAsync(uri);
      setCaptureNotice("캡처를 사진 보관함에 저장했습니다.");
      Alert.alert("캡처 저장 완료", "현재 각도기 오버레이를 사진 보관함에 저장했습니다.");
      setMenuMode(null);
    } catch {
      setCaptureNotice("캡처 저장에 실패했습니다. 권한과 저장 공간을 확인해 주세요.");
      Alert.alert("캡처 실패", "저장 중 문제가 발생했습니다. 권한과 저장 공간을 확인해 주세요.");
    } finally {
      setIsSavingCapture(false);
    }
  };

  const closeApp = () => {
    setMenuMode(null);
    if (Platform.OS === "android") {
      BackHandler.exitApp();
      return;
    }
    Alert.alert("앱 종료", "iOS에서는 운영체제 정책상 앱을 직접 종료할 수 없습니다. 홈 화면으로 이동해 주세요.");
  };

  const openOverlayPermissionSettings = async () => {
    if (Platform.OS !== "android") {
      Alert.alert("Android 전용 기능", "다른 앱 위 표시는 Android APK에서만 설정할 수 있습니다.");
      return;
    }
    if (isNativeOverlaySupported) {
      await handleSystemPermissionRequest();
      return;
    }
    try {
      await IntentLauncher.startActivityAsync(IntentLauncher.ActivityAction.MANAGE_OVERLAY_PERMISSION, {
        data: `package:${ANDROID_PACKAGE}`,
      });
      setOverlayPermissionFlowOpened(true);
    } catch {
      Alert.alert("설정 화면을 열 수 없음", "Android 설정에서 360도의 ‘다른 앱 위에 표시’를 직접 허용해 주세요.");
    }
  };

  const systemStatusText = !systemOverlay.supported
    ? "Android APK에서 사용 가능"
    : !systemOverlay.permission
      ? "다른 앱 위 표시 권한 필요"
      : systemOverlay.running
        ? systemOverlay.locked
          ? "지도 위에 표시 중 · 잠금"
          : "지도 위에 표시 중 · 측정 가능"
        : "꺼짐 · 네이버지도·카카오맵 위에 띄우기";
  const systemStatusColor = !systemOverlay.supported
    ? "#7A8A99"
    : !systemOverlay.permission
      ? "#FFB84D"
      : systemOverlay.running
        ? "#22D3EE"
        : "#7A8A99";

  return (
    <ScreenContainer edges={["top", "bottom", "left", "right"]} containerClassName="bg-background" safeAreaClassName="bg-background">
      <StatusBar style="light" />
      <View style={styles.screen}>
        <View style={styles.header}>
          <Pressable
            onPress={() => router.push("/settings")}
            hitSlop={10}
            style={({ pressed }) => [styles.settingsButton, pressed && styles.pressed]}
          >
            <Text style={styles.settingsButtonText}>⚙️</Text>
          </Pressable>
          <Text style={styles.brand}>360도</Text>
          <Text style={styles.measureLabel}>측정 각도</Text>
          <Text style={styles.measureValue}>{latestAngle === null ? "—°" : `${latestAngle.toFixed(1)}°`}</Text>
          {activeReadingCount > 0 ? (
            <View style={styles.readingRow}>
              <View style={styles.readingChips}>
                {angles.map((angle, slot) => angle === null ? null : (
                  <Pressable
                    key={`reading-${slot}`}
                    onPress={() => clearAngleSlot(slot)}
                    style={({ pressed }) => [styles.readingChip, { borderColor: READING_COLORS[slot] }, pressed && styles.pressed]}
                  >
                    <View style={[styles.readingDot, { backgroundColor: READING_COLORS[slot] }]} />
                    <Text style={[styles.readingChipText, { color: READING_COLORS[slot] }]}>{formatReadingLabel(slot, angle)}</Text>
                  </Pressable>
                ))}
              </View>
              <Pressable onPress={clearAllAngles} style={({ pressed }) => [styles.clearChip, pressed && styles.pressed]}>
                <Text style={styles.clearChipText}>지우기</Text>
              </Pressable>
            </View>
          ) : (
            <Text style={styles.readingHint}>터치할 때마다 최대 3개까지 각도를 함께 표시합니다.</Text>
          )}
          {overlayLocked ? <View style={styles.lockBadge}><Text style={styles.lockBadgeText}>오버레이 잠금</Text></View> : null}
          {overlayPermissionFlowOpened ? <Text style={styles.permissionHint}>권한을 허용한 뒤 앱으로 돌아오면 각도기가 자동으로 켜집니다.</Text> : null}
          {captureNotice ? <Text style={styles.captureHint}>{captureNotice}</Text> : null}
        </View>

        <View ref={workspaceRef} collapsable={false} {...workspacePanResponder.panHandlers} style={[styles.workspace, { width: workspaceSize, height: workspaceSize }]}>
          {overlayVisible ? <ProtractorOverlay center={centerForWorkspace} size={protractorSize} angles={angles} /> : null}
          <AnnotationLayer marks={marks} />
        </View>

        <View style={styles.systemBar}>
          <View style={[styles.systemDot, { backgroundColor: systemStatusColor }]} />
          <View style={styles.systemTextWrap}>
            <Text style={styles.systemTitle}>다른 앱 위 오버레이</Text>
            <Text style={styles.systemStatus} numberOfLines={1}>{systemStatusText}</Text>
          </View>
          {systemOverlay.supported ? (
            <>
              {!systemOverlay.permission ? (
                <Pressable onPress={() => void handleSystemPermissionRequest()} style={({ pressed }) => [styles.systemButton, pressed && styles.pressed]}>
                  <Text style={styles.systemButtonText}>권한</Text>
                </Pressable>
              ) : null}
              {systemOverlay.running && systemOverlay.angles.length > 0 ? (
                <Pressable onPress={() => void handleClearSystemAngles()} style={({ pressed }) => [styles.systemButton, pressed && styles.pressed]}>
                  <Text style={styles.systemButtonText}>각도 지우기</Text>
                </Pressable>
              ) : null}
              <Pressable
                disabled={systemOverlayBusy}
                onPress={() => void handleSystemOverlayToggle()}
                style={({ pressed }) => [styles.systemButton, styles.systemPrimaryButton, systemOverlay.running && styles.systemStopButton, systemOverlayBusy && styles.disabledAction, pressed && styles.pressed]}
              >
                <Text style={styles.systemPrimaryText}>{systemOverlayBusy ? "…" : systemOverlay.running ? "끄기" : "켜기"}</Text>
              </Pressable>
            </>
          ) : (
            <Text style={styles.systemHint}>APK 전용</Text>
          )}
        </View>

        <Text style={styles.gestureHint}>{overlayVisible ? overlayLocked ? `잠금됨 · ${snapStep}° 스냅 측정 · 길게 터치해 해제` : `화면 어디든 터치: ${snapStep}° 스냅 · 드래그: 이동 · 두 손가락: 확대` : "오버레이가 삭제되었습니다. 길게 터치해 메뉴에서 표시하세요."}</Text>
        <Text style={styles.credit}>제작자: yudami</Text>
      </View>

      <Modal visible={menuMode !== null} transparent animationType="fade" onRequestClose={() => setMenuMode(null)}>
        <Pressable onPress={() => setMenuMode(null)} style={styles.modalBackdrop}>
          <Pressable onPress={(event) => event.stopPropagation()} style={styles.menuCard}>
            {menuMode === "tools" ? (
              <View>
                <Text style={styles.menuTitle}>표시</Text>
                <View style={styles.menuRow}>
                  <Pressable onPress={() => setMenuMode("note")} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>메모</Text></Pressable>
                  <Pressable onPress={() => addMark("rectangle")} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>사각형</Text></Pressable>
                  <Pressable onPress={() => addMark("circle")} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>원형</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable disabled={marks.length === 0} onPress={removeLastMark} style={({ pressed }) => [styles.menuAction, marks.length === 0 && styles.disabledAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>마지막 취소</Text></Pressable>
                  <Pressable disabled={marks.length === 0} onPress={clearMarks} style={({ pressed }) => [styles.menuAction, styles.exitAction, marks.length === 0 && styles.disabledAction, pressed && styles.pressed]}><Text style={[styles.menuActionText, styles.exitActionText]}>주석 전체 지우기</Text></Pressable>
                </View>
                <Text style={styles.menuSectionLabel}>측정 스냅</Text>
                <View style={styles.menuRow}>
                  {[1, 5, 10].map((value) => <Pressable key={value} onPress={() => { setSnapStep(value); setMenuMode(null); }} style={({ pressed }) => [styles.menuAction, snapStep === value && styles.activeSnapAction, pressed && styles.pressed]}><Text style={[styles.menuActionText, snapStep === value && styles.activeSnapText]}>{value}°</Text></Pressable>)}
                </View>
                <Text style={styles.menuSectionLabel}>각도</Text>
                <View style={styles.menuRow}>
                  <Pressable disabled={activeReadingCount === 0} onPress={() => { clearAllAngles(); setMenuMode(null); }} style={({ pressed }) => [styles.menuAction, activeReadingCount === 0 && styles.disabledAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>각도 지우기</Text></Pressable>
                  <Pressable disabled={!systemOverlay.running} onPress={() => { setMenuMode(null); void handleClearSystemAngles(); }} style={({ pressed }) => [styles.menuAction, !systemOverlay.running && styles.disabledAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>화면 각도 지우기</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable onPress={() => void saveCapture()} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>{isSavingCapture ? "저장 중" : "캡처"}</Text></Pressable>
                  <Pressable onPress={placeOverlayAtCenter} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>가운데</Text></Pressable>
                  <Pressable onPress={overlayVisible ? removeOverlay : placeOverlayAtCenter} style={({ pressed }) => [styles.menuAction, styles.exitAction, pressed && styles.pressed]}><Text style={[styles.menuActionText, styles.exitActionText]}>{overlayVisible ? "삭제" : "표시"}</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable onPress={() => void toggleOverlayLock()} style={({ pressed }) => [styles.menuAction, overlayLocked && styles.lockAction, pressed && styles.pressed]}><Text style={[styles.menuActionText, overlayLocked && styles.lockActionText]}>{overlayLocked ? "잠금 해제" : "오버레이 잠금"}</Text></Pressable>
                  <Pressable onPress={resetWorkspace} style={({ pressed }) => [styles.menuAction, pressed && styles.pressed]}><Text style={styles.menuActionText}>전체 초기화</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable onPress={() => void openOverlayPermissionSettings()} style={({ pressed }) => [styles.menuAction, styles.permissionAction, pressed && styles.pressed]}><Text style={styles.permissionActionText}>다른 앱 위 표시 권한</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable disabled={!systemOverlay.supported || systemOverlayBusy} onPress={() => { setMenuMode(null); void handleSystemOverlayToggle(); }} style={({ pressed }) => [styles.menuAction, styles.systemMenuAction, (!systemOverlay.supported || systemOverlayBusy) && styles.disabledAction, pressed && styles.pressed]}><Text style={styles.systemMenuActionText}>{systemOverlay.running ? "시스템 오버레이 끄기" : "시스템 오버레이 켜기"}</Text></Pressable>
                </View>
                <View style={styles.menuRow}>
                  <Pressable onPress={closeApp} style={({ pressed }) => [styles.menuAction, styles.exitAction, pressed && styles.pressed]}><Text style={[styles.menuActionText, styles.exitActionText]}>앱 끄기</Text></Pressable>
                </View>
              </View>
            ) : null}
            {menuMode === "note" ? (
              <View>
                <Text style={styles.menuTitle}>메모</Text>
                <TextInput value={noteText} onChangeText={setNoteText} placeholder="텍스트 입력" placeholderTextColor="#7A8A99" multiline autoFocus maxLength={80} style={styles.noteInput} />
                <Pressable onPress={() => addMark("note", noteText.trim() || "메모")} style={({ pressed }) => [styles.saveNoteButton, pressed && styles.pressed]}><Text style={styles.saveNoteText}>추가</Text></Pressable>
              </View>
            ) : null}
          </Pressable>
        </Pressable>
      </Modal>
    </ScreenContainer>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, alignItems: "center", justifyContent: "space-between", backgroundColor: INK, paddingHorizontal: 12, paddingVertical: 8 },
  header: { width: "100%", alignItems: "center", paddingTop: 2 },
  settingsButton: { position: "absolute", right: 2, top: -2, width: 34, height: 34, borderRadius: 17, borderWidth: 1, borderColor: "rgba(132,191,208,0.5)", backgroundColor: "rgba(247,250,252,0.08)", alignItems: "center", justifyContent: "center" },
  settingsButtonText: { fontSize: 14 },
  brand: { color: "rgba(247,250,252,0.66)", fontSize: 13, fontWeight: "800", letterSpacing: 1.1 },
  measureLabel: { color: "rgba(247,250,252,0.68)", fontSize: 12, fontWeight: "700", marginTop: 7, letterSpacing: 0.6 },
  measureValue: { color: PAPER, fontSize: 46, lineHeight: 53, fontWeight: "800", letterSpacing: -1.6 },
  readingRow: { flexDirection: "row", alignItems: "center", gap: 6, marginTop: 2, maxWidth: "100%" },
  readingChips: { flexDirection: "row", flexWrap: "wrap", justifyContent: "center", gap: 4, flexShrink: 1 },
  readingChip: { flexDirection: "row", alignItems: "center", gap: 4, borderWidth: 1, borderRadius: 8, backgroundColor: "rgba(247,250,252,0.10)", paddingHorizontal: 6, paddingVertical: 2.5 },
  readingDot: { width: 5, height: 5, borderRadius: 3 },
  readingChipText: { fontSize: 10, fontWeight: "800", letterSpacing: 0.2 },
  readingHint: { color: "rgba(247,250,252,0.45)", fontSize: 9.5, fontWeight: "600", marginTop: 3, textAlign: "center" },
  clearChip: { minHeight: 22, borderRadius: 7, borderWidth: 1, borderColor: "rgba(255,107,107,0.65)", backgroundColor: "rgba(255,107,107,0.14)", paddingHorizontal: 8, alignItems: "center", justifyContent: "center" },
  clearChipText: { color: "#FF9B9B", fontSize: 10, fontWeight: "800" },
  lockBadge: { borderRadius: 9, backgroundColor: "rgba(255,159,28,0.20)", borderWidth: 1, borderColor: "rgba(255,159,28,0.72)", marginTop: 3, paddingHorizontal: 8, paddingVertical: 3 },
  lockBadgeText: { color: "#FFB84D", fontSize: 10, fontWeight: "800", letterSpacing: 0.5 },
  permissionHint: { color: "rgba(247,250,252,0.65)", fontSize: 9, lineHeight: 12, fontWeight: "600", marginTop: 3, textAlign: "center" },
  captureHint: { color: "#9CEFF5", fontSize: 10, lineHeight: 13, fontWeight: "700", marginTop: 3, textAlign: "center" },
  systemBar: { flexDirection: "row", alignItems: "center", gap: 8, width: "100%", maxWidth: 420, borderRadius: 12, borderWidth: 1, borderColor: "rgba(132,191,208,0.35)", backgroundColor: "rgba(247,250,252,0.06)", paddingHorizontal: 10, paddingVertical: 6 },
  systemDot: { width: 8, height: 8, borderRadius: 4 },
  systemTextWrap: { flex: 1 },
  systemTitle: { color: "rgba(247,250,252,0.92)", fontSize: 11, fontWeight: "800", letterSpacing: 0.2 },
  systemStatus: { color: "rgba(247,250,252,0.62)", fontSize: 9.5, fontWeight: "600", marginTop: 1 },
  systemHint: { color: "rgba(247,250,252,0.55)", fontSize: 9.5, fontWeight: "700" },
  systemButton: { minHeight: 26, minWidth: 40, borderRadius: 8, borderWidth: 1, borderColor: "rgba(132,191,208,0.65)", backgroundColor: "rgba(234,248,252,0.12)", alignItems: "center", justifyContent: "center", paddingHorizontal: 8 },
  systemButtonText: { color: "#B8ECF5", fontSize: 10.5, fontWeight: "800" },
  systemPrimaryButton: { borderColor: "rgba(34,211,238,0.85)", backgroundColor: "rgba(34,211,238,0.22)" },
  systemStopButton: { borderColor: "rgba(255,184,77,0.8)", backgroundColor: "rgba(255,184,77,0.18)" },
  systemPrimaryText: { color: "#E6FBFF", fontSize: 10.5, fontWeight: "800" },
  systemMenuAction: { borderColor: "#84BFD0", backgroundColor: "#EAF8FC" },
  systemMenuActionText: { color: "#075B73", fontSize: 12, fontWeight: "800" },
  workspace: { position: "relative", overflow: "visible", backgroundColor: "transparent" },
  gestureHint: { color: "rgba(247,250,252,0.72)", fontSize: 10, lineHeight: 14, fontWeight: "700", textAlign: "center", paddingHorizontal: 12 },
  credit: { color: "rgba(247,250,252,0.42)", fontSize: 9.5, fontWeight: "700", letterSpacing: 0.5, marginTop: 4 },
  modalBackdrop: { flex: 1, justifyContent: "flex-end", alignItems: "center", backgroundColor: "rgba(0,0,0,0.20)", paddingBottom: 28 },
  menuCard: { width: "76%", maxWidth: 280, borderRadius: 16, backgroundColor: "rgba(247,250,252,0.98)", padding: 10, shadowColor: "#000000", shadowOpacity: 0.22, shadowRadius: 12, shadowOffset: { width: 0, height: 5 }, elevation: 8 },
  menuTitle: { color: INK, fontSize: 14, fontWeight: "800", marginBottom: 8, textAlign: "center" },
  menuSectionLabel: { color: "#60727E", fontSize: 10, fontWeight: "800", letterSpacing: 0.4, marginTop: 10, textTransform: "uppercase" },
  menuRow: { flexDirection: "row", gap: 7, marginTop: 7 },
  menuAction: { flex: 1, minHeight: 38, borderRadius: 10, borderWidth: 1, borderColor: "#D4DEE4", alignItems: "center", justifyContent: "center", backgroundColor: "#FFFFFF" },
  menuActionText: { color: INK, fontSize: 12, fontWeight: "800" },
  exitAction: { borderColor: "#F3B5B1", backgroundColor: "#FFF5F4" },
  exitActionText: { color: "#C83E37" },
  lockAction: { borderColor: "#E1AC50", backgroundColor: "#FFF7E8" },
  lockActionText: { color: "#9C6100" },
  permissionAction: { borderColor: "#84BFD0", backgroundColor: "#EAF8FC" },
  permissionActionText: { color: "#075B73", fontSize: 12, fontWeight: "800" },
  activeSnapAction: { borderColor: "#00AABE", backgroundColor: "#DFF9FC" },
  activeSnapText: { color: "#075B73" },
  disabledAction: { opacity: 0.42 },
  noteInput: { minHeight: 68, maxHeight: 92, borderRadius: 10, borderWidth: 1, borderColor: "#D4DEE4", backgroundColor: "#FFFFFF", color: INK, fontSize: 14, lineHeight: 19, paddingHorizontal: 10, paddingVertical: 8, textAlignVertical: "top" },
  saveNoteButton: { minHeight: 38, borderRadius: 10, backgroundColor: INK, alignItems: "center", justifyContent: "center", marginTop: 8 },
  saveNoteText: { color: PAPER, fontSize: 13, fontWeight: "800" },
  pressed: { opacity: 0.72, transform: [{ scale: 0.97 }] },
});
