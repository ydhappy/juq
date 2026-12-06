import { useRouter } from "expo-router";
import { useCallback, useEffect, useMemo, useState } from "react";
import { AppState, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View, BackHandler } from "react-native";
import Svg, { Circle, Line, Text as SvgText } from "react-native-svg";

import { ScreenContainer } from "@/components/screen-container";
import {
  DEFAULT_OVERLAY_SETTINGS,
  IDLE_OVERLAY_STATE,
  MAX_TEXT_SCALE,
  MIN_TEXT_SCALE,
  ensureNotificationPermission,
  exitApp,
  getOverlaySettings,
  getOverlayState,
  moveTaskToBack,
  pauseSystemOverlay,
  requestOverlayPermission,
  setOverlaySettings,
  showOverlayTips,
  startSystemOverlay,
  stopSystemOverlay,
  subscribeOverlayState,
  type OverlaySettings,
  type OverlayState,
} from "@/lib/native-overlay";

const INK = "#0D1B2A";
const PAPER = "#F7FAFC";
const HEX_PATTERN = /^#?[0-9a-fA-F]{6}$/;

/** High-contrast colours that stay readable over a map; any #RRGGBB works through the hex field. */
const PALETTE: { name: string; value: string }[] = [
  { name: "흰색", value: "#F7FAFC" },
  { name: "검정", value: "#111827" },
  { name: "네이비", value: "#1E3A8A" },
  { name: "빨강", value: "#EF4444" },
  { name: "주황", value: "#F97316" },
  { name: "노랑", value: "#FACC15" },
  { name: "초록", value: "#22C55E" },
  { name: "시안", value: "#00D6E6" },
  { name: "파랑", value: "#2E7CF6" },
  { name: "보라", value: "#A855F7" },
];

const TEXT_SCALE_STEPS = [1, 1.5, 2];
const TEXT_SCALE_STEP = 0.1;

function normalizeHex(value: string) {
  const trimmed = value.trim();
  return trimmed.startsWith("#") ? trimmed.toUpperCase() : `#${trimmed.toUpperCase()}`;
}

function clampTextScale(value: number) {
  return Math.round(Math.min(MAX_TEXT_SCALE, Math.max(MIN_TEXT_SCALE, value)) * 100) / 100;
}

function pointAt(cx: number, cy: number, radius: number, angle: number) {
  const radians = (angle * Math.PI) / 180;
  return { x: cx + radius * Math.sin(radians), y: cy - radius * Math.cos(radians) };
}

/** Small live preview of what the native overlay draws with the chosen colour and text scale. */
function OverlayPreview({ accentColor, textScale }: OverlaySettings) {
  const size = 168;
  const center = size / 2;
  const radius = center - 6;
  const ticks = useMemo(() => Array.from({ length: 36 }, (_, index) => index * 10), []);
  const readings = useMemo(() => [40, 210], []);

  return (
    <Svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
      <Circle cx={center} cy={center} r={radius} fill="transparent" stroke={accentColor} strokeWidth={2} strokeOpacity={0.9} />
      <Circle cx={center} cy={center} r={radius * 0.9} fill="transparent" stroke={accentColor} strokeWidth={1} strokeOpacity={0.55} strokeDasharray="4 3" />
      {[0, 120, 240].map((angle) => {
        const end = pointAt(center, center, radius * 0.9, angle);
        return <Line key={`sector-${angle}`} x1={center} y1={center} x2={end.x} y2={end.y} stroke={accentColor} strokeWidth={1} strokeOpacity={0.55} strokeDasharray="4 3" />;
      })}
      {ticks.map((angle) => {
        const isMajor = angle % 30 === 0;
        const outer = pointAt(center, center, radius, angle);
        const inner = pointAt(center, center, radius - (isMajor ? 12 : 6), angle);
        return <Line key={`tick-${angle}`} x1={outer.x} y1={outer.y} x2={inner.x} y2={inner.y} stroke={accentColor} strokeWidth={isMajor ? 1.6 : 0.8} strokeOpacity={isMajor ? 0.95 : 0.6} />;
      })}
      {[0, 90, 180, 270].map((angle) => {
        const label = angle === 0 ? "북·0" : `${angle}`;
        const spot = pointAt(center, center, radius - 22, angle);
        return (
          <SvgText key={`label-${angle}`} x={spot.x} y={spot.y + 3} fill={accentColor} fontSize={9 * textScale} fontWeight="700" textAnchor="middle">
            {label}
          </SvgText>
        );
      })}
      {readings.map((angle, index) => {
        const end = pointAt(center, center, radius * 0.94, angle);
        return (
          <Line key={`reading-${angle}`} x1={center} y1={center} x2={end.x} y2={end.y} stroke={accentColor} strokeWidth={index === 0 ? 3 : 2} strokeOpacity={index === 0 ? 1 : 0.75} strokeLinecap="round" />
        );
      })}
      {readings.map((angle, index) => {
        const end = pointAt(center, center, radius * 0.94, angle);
        return (
          <Circle key={`cap-${angle}`} cx={end.x} cy={end.y} r={8} fill={accentColor} stroke={INK} strokeWidth={1} />
        );
      })}
      {readings.map((angle, index) => {
        const end = pointAt(center, center, radius * 0.94, angle);
        return (
          <SvgText key={`cap-num-${angle}`} x={end.x} y={end.y + 3} fill={INK} fontSize={8.5 * textScale} fontWeight="800" textAnchor="middle">
            {index + 1}
          </SvgText>
        );
      })}
      <Circle cx={center} cy={center} r={5} fill={accentColor} fillOpacity={0.3} stroke={INK} strokeWidth={1} strokeOpacity={0.3} />
    </Svg>
  );
}

export default function SettingsScreen() {
  const router = useRouter();
  const [settings, setSettings] = useState<OverlaySettings>(DEFAULT_OVERLAY_SETTINGS);
  const [hexInput, setHexInput] = useState(DEFAULT_OVERLAY_SETTINGS.accentColor);
  const [hexError, setHexError] = useState<string | null>(null);
  const [tipNote, setTipNote] = useState<string | null>(null);
  const [loaded, setLoaded] = useState(false);
  const [overlayState, setOverlayState] = useState<OverlayState>(IDLE_OVERLAY_STATE);

  useEffect(() => {
    let mounted = true;
    void getOverlaySettings().then((stored) => {
      if (!mounted) return;
      setSettings(stored);
      setHexInput(stored.accentColor);
      setLoaded(true);
    });
    void getOverlayState().then((state) => {
      if (mounted) setOverlayState(state);
    });
    const sub = subscribeOverlayState((partial) => {
      if (mounted) setOverlayState((prev) => ({ ...prev, ...partial }));
    });
    const appStateSub = AppState.addEventListener("change", (nextState) => {
      if (nextState === "active" && mounted) {
        void getOverlayState().then((state) => {
          if (mounted) setOverlayState(state);
        });
      }
    });
    return () => {
      mounted = false;
      sub?.remove();
      appStateSub.remove();
    };
  }, []);

  // 설정 화면이 앞에 있는 동안에는 오버레이가 이 화면을 가리지 않게 즉시 내린다.
  // (서비스와 측정 각도는 그대로 두고 창만 숨기므로, 돌아가면 각도가 살아 있다.)
  useEffect(() => {
    void pauseSystemOverlay();
    // v3.5 (M-8): Android 13+ 알림 권한을 여기서 1회 요청한다. 액티비티가 화면 맨 앞에 있을 때라야
    // 시스템 대화상자가 안정적으로 뜨고, 거부해도 오버레이 자체는 그대로 동작한다.
    void ensureNotificationPermission();
  }, []);

  const apply = useCallback(async (next: OverlaySettings) => {
    setSettings(next);
    setHexInput(next.accentColor);
    setHexError(null);
    await setOverlaySettings(next);
  }, []);

  const pickColor = (value: string) => {
    void apply({ ...settings, accentColor: value });
  };

  const submitHex = () => {
    const candidate = hexInput.trim();
    if (!HEX_PATTERN.test(candidate)) {
      setHexError("#RRGGBB 형식으로 입력해 주세요. 예: #FACC15");
      return;
    }
    void apply({ ...settings, accentColor: normalizeHex(candidate) });
  };

  const changeTextScale = (value: number) => {
    void apply({ ...settings, textScale: clampTextScale(value) });
  };

  // 사용 팁 다시 보기: 오버레이가 돌고 있으면 지금 바로 띄운다(체크박스는 저장된 상태 그대로).
  // 홈·최근 앱·뒤로가기로 이 화면을 벗어나면 카드도 함께 닫힌다(v3.5, R-2).
  const reopenTips = useCallback(async () => {
    const shownNow = await showOverlayTips();
    setTipNote(
      shownNow
        ? "사용 팁을 화면 위에 다시 띄웠습니다. '확인 · 시작하기', ✕, 뒤로가기 중 하나로 닫을 수 있습니다."
        : "사용 팁을 다시 켰습니다. 다음에 오버레이가 시작될 때 표시됩니다.",
    );
  }, []);

  // '오버레이 실행' / '오버레이로 돌아가기'와 Android 뒤로가기:
  // 설정 화면을 뒤로 내린 뒤(MainActivity.onStop → flushDeferredShow) 오버레이를 안정적으로 띄운다.
  const leave = useCallback(async () => {
    if (!overlayState.permission) {
      await requestOverlayPermission();
      setOverlayState(await getOverlayState());
      return;
    }
    await startSystemOverlay();
    await moveTaskToBack();
  }, [overlayState.permission]);

  const handleEnableOverlay = useCallback(async () => {
    if (!overlayState.permission) {
      await requestOverlayPermission();
      setOverlayState(await getOverlayState());
      return;
    }
    await startSystemOverlay();
    await moveTaskToBack();
  }, [overlayState.permission]);

  // 설정 화면의 ✕: 오버레이를 끄고 앱을 완전히 종료한다.
  const closeApp = useCallback(async () => {
    const exited = await exitApp();
    if (!exited) {
      await stopSystemOverlay();
    }
  }, []);

  // Android 뒤로가기는 설정 화면을 닫고 오버레이만 남긴다(프리뷰 화면으로 가지 않게).
  useEffect(() => {
    if (Platform.OS !== "android") return;
    const subscription = BackHandler.addEventListener("hardwareBackPress", () => {
      void leave();
      return true;
    });
    return () => subscription.remove();
  }, [leave]);

  const textScaleLabel = `×${settings.textScale.toFixed(1)}`;

  return (
    <ScreenContainer edges={["top", "bottom", "left", "right"]} containerClassName="bg-background" safeAreaClassName="bg-background">
      <View style={styles.screen}>
        <View style={styles.header}>
          <View style={styles.headerRow}>
            <View>
              <Text style={styles.title}>360도 설정</Text>
              <Text style={styles.subtitle}>각도기 오버레이 표시 방식</Text>
            </View>
            <Pressable
              onPress={() => void closeApp()}
              accessibilityRole="button"
              accessibilityLabel="앱 종료"
              style={({ pressed }) => [styles.closeButton, pressed && styles.pressed]}
            >
              <Text style={styles.closeButtonText}>✕</Text>
            </Pressable>
          </View>
        </View>

        <ScrollView style={styles.body} contentContainerStyle={styles.bodyContent} showsVerticalScrollIndicator={false}>
          {(!overlayState.permission || overlayState.lastError) ? (
            <View style={styles.statusCard}>
              <View style={styles.statusMeta}>
                <Text style={styles.statusTitle}>
                  {overlayState.permission ? "오버레이를 바로 띄우지 못했습니다" : "다른 앱 위 오버레이 권한이 필요합니다"}
                </Text>
                <Text style={styles.statusDesc}>
                  {overlayState.lastError ?? "네이버지도·카카오맵 위에 각도기를 띄우려면 권한을 켜 주세요."}
                </Text>
              </View>
              <Pressable onPress={() => void handleEnableOverlay()} style={({ pressed }) => [styles.statusButton, pressed && styles.pressed]}>
                <Text style={styles.statusButtonText}>{overlayState.permission ? "다시 켜기" : "켜기"}</Text>
              </Pressable>
            </View>
          ) : null}

          <View style={styles.previewCard}>
            <OverlayPreview accentColor={settings.accentColor} textScale={settings.textScale} />
            <View style={styles.previewMeta}>
              <Text style={styles.previewValue}>{settings.accentColor}</Text>
              <Text style={styles.previewLabel}>120° 가이드 · 눈금 · 숫자 · 각도선 통일</Text>
              <Text style={styles.previewLabel}>글자 크기 {textScaleLabel}</Text>
            </View>
          </View>

          <Text style={styles.sectionTitle}>숫자 · 원 · 눈금 · 선 색상</Text>
          <View style={styles.swatchGrid}>
            {PALETTE.map((entry) => {
              const selected = entry.value.toUpperCase() === settings.accentColor.toUpperCase();
              return (
                <Pressable
                  key={entry.value}
                  onPress={() => pickColor(entry.value)}
                  style={({ pressed }) => [styles.swatchCell, selected && styles.swatchCellSelected, pressed && styles.pressed]}
                >
                  <View style={[styles.swatch, { backgroundColor: entry.value }, selected && styles.swatchSelected]} />
                  <Text style={[styles.swatchName, selected && styles.swatchNameSelected]}>{entry.name}</Text>
                </Pressable>
              );
            })}
          </View>

          <View style={styles.hexRow}>
            <TextInput
              value={hexInput}
              onChangeText={(value) => {
                setHexInput(value);
                setHexError(null);
              }}
              onSubmitEditing={submitHex}
              placeholder="#RRGGBB"
              placeholderTextColor="#7A8A99"
              autoCapitalize="characters"
              autoCorrect={false}
              maxLength={7}
              style={styles.hexInput}
            />
            <Pressable onPress={submitHex} style={({ pressed }) => [styles.hexButton, pressed && styles.pressed]}>
              <Text style={styles.hexButtonText}>적용</Text>
            </Pressable>
          </View>
          {hexError ? <Text style={styles.hexError}>{hexError}</Text> : null}

          <Text style={styles.sectionTitle}>글자 크기</Text>
          <View style={styles.scaleRow}>
            <Pressable
              onPress={() => changeTextScale(settings.textScale - TEXT_SCALE_STEP)}
              disabled={settings.textScale <= MIN_TEXT_SCALE}
              style={({ pressed }) => [styles.stepButton, settings.textScale <= MIN_TEXT_SCALE && styles.disabled, pressed && styles.pressed]}
            >
              <Text style={styles.stepButtonText}>−</Text>
            </Pressable>
            <View style={styles.scaleValueBox}>
              <Text style={styles.scaleValue}>{textScaleLabel}</Text>
              <Text style={styles.scaleHint}>1.0x – 2.0x</Text>
            </View>
            <Pressable
              onPress={() => changeTextScale(settings.textScale + TEXT_SCALE_STEP)}
              disabled={settings.textScale >= MAX_TEXT_SCALE}
              style={({ pressed }) => [styles.stepButton, settings.textScale >= MAX_TEXT_SCALE && styles.disabled, pressed && styles.pressed]}
            >
              <Text style={styles.stepButtonText}>+</Text>
            </Pressable>
          </View>
          <View style={styles.presetRow}>
            {TEXT_SCALE_STEPS.map((step) => {
              const selected = Math.abs(settings.textScale - step) < 0.005;
              return (
                <Pressable
                  key={step}
                  onPress={() => changeTextScale(step)}
                  style={({ pressed }) => [styles.presetChip, selected && styles.presetChipSelected, pressed && styles.pressed]}
                >
                  <Text style={[styles.presetChipText, selected && styles.presetChipTextSelected]}>{step.toFixed(1)}x</Text>
                </Pressable>
              );
            })}
          </View>

          <Text style={styles.sectionTitle}>사용 팁</Text>
          <Pressable
            onPress={() => void reopenTips()}
            accessibilityRole="button"
            accessibilityLabel="사용 팁 다시 보기"
            style={({ pressed }) => [styles.tipButton, pressed && styles.pressed]}
          >
            <Text style={styles.tipButtonText}>사용 팁 다시 보기</Text>
          </Pressable>
          <Text style={styles.tipHint}>
            {tipNote ?? "처음 실행할 때 나오는 손가락 사용 안내를 다시 띄웁니다."}
          </Text>

          <Text style={styles.note}>
            {loaded
              ? "설정은 누르는 즉시 저장됩니다. 아래 '오버레이 실행'을 누르면 지도 위에 각도기가 뜨고, ✕를 누르면 앱이 완전히 종료됩니다."
              : "저장된 설정을 불러오는 중입니다…"}
          </Text>
        </ScrollView>

        <View style={styles.footer}>
          <Pressable onPress={() => void leave()} style={({ pressed }) => [styles.backButton, pressed && styles.pressed]}>
            <Text style={styles.backButtonText}>
              {!overlayState.permission ? "오버레이 권한 켜기" : overlayState.running ? "오버레이로 돌아가기" : "오버레이 실행"}
            </Text>
          </Pressable>
          <Text style={styles.credit}>제작자: yudami{Platform.OS === "web" ? " · 웹 미리보기" : ""}</Text>
        </View>
      </View>
    </ScreenContainer>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: INK, paddingHorizontal: 14, paddingTop: 6, paddingBottom: 8 },
  header: { width: "100%", paddingBottom: 6 },
  headerRow: { flexDirection: "row", alignItems: "flex-start", justifyContent: "space-between" },
  title: { color: PAPER, fontSize: 24, fontWeight: "800", letterSpacing: -0.4 },
  subtitle: { color: "rgba(247,250,252,0.6)", fontSize: 11.5, fontWeight: "700", marginTop: 2 },
  closeButton: { width: 34, height: 34, borderRadius: 17, borderWidth: 1, borderColor: "rgba(132,191,208,0.5)", alignItems: "center", justifyContent: "center", backgroundColor: "rgba(247,250,252,0.08)" },
  closeButtonText: { color: PAPER, fontSize: 14, fontWeight: "800" },
  body: { flex: 1, width: "100%" },
  bodyContent: { paddingBottom: 14 },
  statusCard: { flexDirection: "row", alignItems: "center", gap: 10, borderRadius: 14, borderWidth: 1, borderColor: "rgba(34,211,238,0.55)", backgroundColor: "rgba(34,211,238,0.12)", padding: 12, marginTop: 4, marginBottom: 8 },
  statusMeta: { flex: 1, gap: 2 },
  statusTitle: { color: PAPER, fontSize: 12.5, fontWeight: "800" },
  statusDesc: { color: "rgba(247,250,252,0.72)", fontSize: 10.5, fontWeight: "600", lineHeight: 14 },
  statusButton: { paddingHorizontal: 14, minHeight: 36, borderRadius: 10, backgroundColor: "#22D3EE", alignItems: "center", justifyContent: "center" },
  statusButtonText: { color: INK, fontSize: 12.5, fontWeight: "800" },
  previewCard: { flexDirection: "row", alignItems: "center", gap: 12, borderRadius: 16, borderWidth: 1, borderColor: "rgba(132,191,208,0.32)", backgroundColor: "rgba(247,250,252,0.07)", paddingVertical: 10, paddingHorizontal: 12, marginTop: 4 },
  previewMeta: { flex: 1, gap: 3 },
  previewValue: { color: PAPER, fontSize: 15, fontWeight: "800", letterSpacing: 0.4 },
  previewLabel: { color: "rgba(247,250,252,0.62)", fontSize: 10, fontWeight: "600", lineHeight: 13 },
  sectionTitle: { color: PAPER, fontSize: 13, fontWeight: "800", marginTop: 16, marginBottom: 8, letterSpacing: 0.2 },
  swatchGrid: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
  swatchCell: { width: "17.5%", alignItems: "center", gap: 4, borderRadius: 12, borderWidth: 1, borderColor: "transparent", paddingVertical: 6 },
  swatchCellSelected: { borderColor: "rgba(34,211,238,0.9)", backgroundColor: "rgba(34,211,238,0.10)" },
  swatch: { width: 34, height: 34, borderRadius: 17, borderWidth: 1, borderColor: "rgba(247,250,252,0.35)" },
  swatchSelected: { borderWidth: 2.5, borderColor: "#22D3EE" },
  swatchName: { color: "rgba(247,250,252,0.7)", fontSize: 9.5, fontWeight: "700" },
  swatchNameSelected: { color: PAPER },
  hexRow: { flexDirection: "row", gap: 8, marginTop: 10 },
  hexInput: { flex: 1, minHeight: 40, borderRadius: 10, borderWidth: 1, borderColor: "rgba(132,191,208,0.5)", backgroundColor: "rgba(247,250,252,0.10)", color: PAPER, fontSize: 14, fontWeight: "700", letterSpacing: 1, paddingHorizontal: 12 },
  hexButton: { minHeight: 40, minWidth: 62, borderRadius: 10, alignItems: "center", justifyContent: "center", backgroundColor: "#22D3EE" },
  hexButtonText: { color: INK, fontSize: 13, fontWeight: "800" },
  hexError: { color: "#FF9B9B", fontSize: 10.5, fontWeight: "700", marginTop: 6 },
  scaleRow: { flexDirection: "row", alignItems: "center", gap: 10 },
  stepButton: { width: 52, height: 46, borderRadius: 12, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.6)", backgroundColor: "rgba(247,250,252,0.10)" },
  stepButtonText: { color: PAPER, fontSize: 22, fontWeight: "800", lineHeight: 24 },
  scaleValueBox: { flex: 1, height: 46, borderRadius: 12, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(34,211,238,0.14)", borderWidth: 1, borderColor: "rgba(34,211,238,0.55)" },
  scaleValue: { color: "#E6FBFF", fontSize: 17, fontWeight: "800" },
  scaleHint: { color: "rgba(247,250,252,0.55)", fontSize: 9, fontWeight: "700", marginTop: 1 },
  presetRow: { flexDirection: "row", gap: 7, marginTop: 8 },
  presetChip: { flex: 1, minHeight: 34, borderRadius: 10, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.45)", backgroundColor: "rgba(247,250,252,0.06)" },
  presetChipSelected: { borderColor: "rgba(34,211,238,0.9)", backgroundColor: "rgba(34,211,238,0.2)" },
  presetChipText: { color: "rgba(247,250,252,0.72)", fontSize: 11, fontWeight: "800" },
  presetChipTextSelected: { color: "#E6FBFF" },
  note: { color: "rgba(247,250,252,0.5)", fontSize: 10, fontWeight: "600", lineHeight: 14, marginTop: 14 },
  tipButton: { minHeight: 44, borderRadius: 12, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.55)", backgroundColor: "rgba(247,250,252,0.08)" },
  tipButtonText: { color: PAPER, fontSize: 13, fontWeight: "800" },
  tipHint: { color: "rgba(247,250,252,0.5)", fontSize: 10, fontWeight: "600", lineHeight: 14, marginTop: 6 },
  footer: { width: "100%", paddingTop: 8, gap: 6, alignItems: "center" },
  backButton: { width: "100%", minHeight: 48, borderRadius: 14, alignItems: "center", justifyContent: "center", backgroundColor: "#22D3EE" },
  backButtonText: { color: INK, fontSize: 15, fontWeight: "800" },
  credit: { color: "rgba(247,250,252,0.42)", fontSize: 9.5, fontWeight: "700", letterSpacing: 0.5 },
  pressed: { opacity: 0.75, transform: [{ scale: 0.98 }] },
  disabled: { opacity: 0.4 },
});
