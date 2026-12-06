import { useRouter } from "expo-router";
import { useCallback, useEffect, useMemo, useState } from "react";
import { BackHandler, Platform, Pressable, ScrollView, StyleSheet, Text, View } from "react-native";
import Svg, { Circle, Line, Text as SvgText } from "react-native-svg";

import { ScreenContainer } from "@/components/screen-container";
import {
  DEFAULT_OVERLAY_SETTINGS,
  MAX_TEXT_SCALE,
  MIN_TEXT_SCALE,
  exitApp,
  getOverlaySettings,
  moveTaskToBack,
  pauseSystemOverlay,
  setOverlaySettings,
  showOverlayTips,
  startSystemOverlay,
  stopSystemOverlay,
  type OverlaySettings,
} from "@/lib/native-overlay";

const INK = "#0D1B2A";
const PAPER = "#F7FAFC";

/** 1·2·3번 핀 색상(#FF4D4F, #2E7CF6, #22C55E)을 제외한 10가지 고대비 색상. */
const PALETTE: { value: string; name: string }[] = [
  { value: "#F7FAFC", name: "하양" },
  { value: "#111827", name: "검정" },
  { value: "#1E3A8A", name: "남색" },
  { value: "#EC4899", name: "분홍" },
  { value: "#F97316", name: "주황" },
  { value: "#FACC15", name: "노랑" },
  { value: "#14B8A6", name: "청록" },
  { value: "#00D6E6", name: "하늘" },
  { value: "#F59E0B", name: "황금" },
  { value: "#A855F7", name: "보라" },
];

const TEXT_SCALE_STEPS = [1, 1.5, 2];
const TEXT_SCALE_STEP = 0.1;

function clampTextScale(value: number) {
  return Math.round(Math.min(MAX_TEXT_SCALE, Math.max(MIN_TEXT_SCALE, value)) * 100) / 100;
}

function pointAt(cx: number, cy: number, radius: number, angle: number) {
  const radians = (angle * Math.PI) / 180;
  return { x: cx + radius * Math.sin(radians), y: cy - radius * Math.cos(radians) };
}

/** Small live preview synced with the native Kotlin overlay: 0°, Pin 1-anchored 120° guide, Pin 1/2 colours. */
function OverlayPreview({ accentColor, textScale }: OverlaySettings) {
  const size = 168;
  const center = size / 2;
  const radius = center - 6;
  const ticks = useMemo(() => Array.from({ length: 72 }, (_, index) => index * 5), []);
  const readings = useMemo(() => [40, 210], []);
  const pinColors = ["#FF4D4F", "#2E7CF6"];
  const guideBase = readings[0];

  return (
    <Svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
      <Circle cx={center} cy={center} r={radius} fill="transparent" stroke={accentColor} strokeWidth={2} strokeOpacity={0.9} />
      <Circle cx={center} cy={center} r={radius * 0.9} fill="transparent" stroke={accentColor} strokeWidth={1} strokeOpacity={0.65} />
      {[0, 120, 240].map((offset) => {
        const end = pointAt(center, center, radius, guideBase + offset);
        return <Line key={`sector-${offset}`} x1={center} y1={center} x2={end.x} y2={end.y} stroke={accentColor} strokeWidth={1.2} strokeOpacity={0.65} />;
      })}
      {ticks.map((angle) => {
        const isMajor = angle % 30 === 0;
        const isMedium = angle % 10 === 0;
        const outer = pointAt(center, center, radius, angle);
        const inner = pointAt(center, center, radius - (isMajor ? 11 : isMedium ? 7 : 4), angle);
        return <Line key={`tick-${angle}`} x1={outer.x} y1={outer.y} x2={inner.x} y2={inner.y} stroke={accentColor} strokeWidth={isMajor ? 1.5 : isMedium ? 1 : 0.6} strokeOpacity={isMajor ? 0.95 : 0.6} />;
      })}
      {[0, 90, 180, 270].map((angle) => {
        const label = `${angle}`;
        const spot = pointAt(center, center, radius - 22, angle);
        return (
          <SvgText key={`label-${angle}`} x={spot.x} y={spot.y + 3} fill={accentColor} fontSize={9 * textScale} fontWeight="700" textAnchor="middle">
            {label}
          </SvgText>
        );
      })}
      {readings.map((angle, index) => {
        const end = pointAt(center, center, radius * 0.92, angle);
        const color = pinColors[index] ?? accentColor;
        return (
          <Line key={`reading-${angle}`} x1={center} y1={center} x2={end.x} y2={end.y} stroke={color} strokeWidth={index === 0 ? 2.6 : 2} strokeLinecap="round" />
        );
      })}
      {readings.map((angle, index) => {
        const end = pointAt(center, center, radius * 0.92, angle);
        const color = pinColors[index] ?? accentColor;
        return (
          <Circle key={`dot-${angle}`} cx={end.x} cy={end.y} r={index === 0 ? 4.2 : 3.5} fill={color} stroke={PAPER} strokeWidth={1.2} />
        );
      })}
      <Circle cx={center} cy={center} r={2.5} fill={accentColor} fillOpacity={0.3} />
      <Circle cx={center} cy={center} r={10} fill="transparent" stroke={accentColor} strokeOpacity={0.47} strokeWidth={1} />
    </Svg>
  );
}

export default function SettingsScreen() {
  const router = useRouter();
  const [settings, setSettings] = useState<OverlaySettings>(DEFAULT_OVERLAY_SETTINGS);

  useEffect(() => {
    let mounted = true;
    void getOverlaySettings().then((stored) => {
      if (!mounted) return;
      setSettings(stored);
    });
    return () => {
      mounted = false;
    };
  }, []);

  // 설정 화면이 앞에 있는 동안에는 오버레이가 이 화면을 가리지 않게 즉시 내린다.
  // (서비스와 측정 각도는 그대로 두고 창만 숨기므로, 돌아가면 각도가 살아 있다.)
  useEffect(() => {
    void pauseSystemOverlay();
  }, []);

  const apply = useCallback(async (next: OverlaySettings) => {
    setSettings(next);
    await setOverlaySettings(next);
  }, []);

  const pickColor = (value: string) => {
    void apply({ ...settings, accentColor: value });
  };

  const changeTextScale = (value: number) => {
    void apply({ ...settings, textScale: clampTextScale(value) });
  };

  // 사용 팁 다시 보기: 오버레이가 돌고 있으면 지금 바로 띄운다(체크박스는 저장된 상태 그대로).
  const reopenTips = useCallback(async () => {
    await showOverlayTips();
  }, []);

  // '오버레이로 돌아가기'와 Android 뒤로가기: 바뀐 설정으로 오버레이를 다시 띄우고 앱을 뒤로 보낸다.
  const leave = useCallback(async () => {
    const started = await startSystemOverlay();
    if (!started) {
      // 권한이 없거나 네이티브 모듈이 없는 빌드: 앱 화면으로 돌아가 권한 안내를 보여 준다.
      router.replace("/");
      return;
    }
    const moved = await moveTaskToBack();
    if (!moved) {
      // 활동이 없어 앱을 내릴 수 없으면, 설정 화면 위에 오버레이가 남지 않게 다시 숨긴다.
      await stopSystemOverlay();
      router.replace("/");
    }
  }, [router]);

  // 설정 화면의 ✕: 오버레이를 끄고 앱을 완전히 종료한다.
  const closeApp = useCallback(async () => {
    const exited = await exitApp();
    if (!exited) {
      await stopSystemOverlay();
      router.replace("/");
    }
  }, [router]);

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
  const selectedColorName =
    PALETTE.find((item) => item.value.toUpperCase() === settings.accentColor.toUpperCase())?.name ??
    "사용자 지정";

  return (
    <ScreenContainer edges={["top", "bottom", "left", "right"]} containerClassName="bg-background" safeAreaClassName="bg-background">
      <View style={styles.screen}>
        <View style={styles.header}>
          <View style={styles.headerRow}>
            <Text style={styles.title}>360도 설정</Text>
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
          <View style={styles.previewCard}>
            <OverlayPreview accentColor={settings.accentColor} textScale={settings.textScale} />
            <View style={styles.previewMeta}>
              <View style={styles.previewColorRow}>
                <View style={[styles.previewDot, { backgroundColor: settings.accentColor }]} />
                <Text style={styles.previewValue}>색상: {selectedColorName}</Text>
              </View>
              <Text style={styles.previewLabel}>글자 크기 {textScaleLabel}</Text>
            </View>
          </View>

          <View style={[styles.swatchGrid, { marginTop: 14 }]}>
            {PALETTE.map((item) => {
              const selected = item.value.toUpperCase() === settings.accentColor.toUpperCase();
              return (
                <Pressable
                  key={item.value}
                  onPress={() => pickColor(item.value)}
                  style={({ pressed }) => [styles.swatchCell, selected && styles.swatchCellSelected, pressed && styles.pressed]}
                >
                  <View style={[styles.swatch, { backgroundColor: item.value }, selected && styles.swatchSelected]} />
                  <Text style={[styles.swatchName, selected && styles.swatchNameSelected]}>{item.name}</Text>
                </Pressable>
              );
            })}
          </View>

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
        </ScrollView>

        <View style={styles.footer}>
          <Pressable onPress={() => void leave()} style={({ pressed }) => [styles.backButton, pressed && styles.pressed]}>
            <Text style={styles.backButtonText}>오버레이로 돌아가기</Text>
          </Pressable>
          <View style={styles.creditRow}>
            <Text style={styles.credit}>제작자: yudami{Platform.OS === "web" ? " · 웹 미리보기" : ""}</Text>
          </View>
        </View>
      </View>
    </ScreenContainer>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: INK, paddingHorizontal: 14, paddingTop: 6, paddingBottom: 8 },
  header: { width: "100%", paddingBottom: 6 },
  headerRow: { flexDirection: "row", alignItems: "flex-start", justifyContent: "space-between" },
  title: { color: PAPER, fontSize: 26, fontWeight: "800", letterSpacing: -0.4 },
  subtitle: { color: "rgba(247,250,252,0.6)", fontSize: 13, fontWeight: "700", marginTop: 2 },
  closeButton: { width: 40, height: 40, borderRadius: 20, borderWidth: 1, borderColor: "rgba(132,191,208,0.5)", alignItems: "center", justifyContent: "center", backgroundColor: "rgba(247,250,252,0.08)" },
  closeButtonText: { color: PAPER, fontSize: 16, fontWeight: "800" },
  body: { flex: 1, width: "100%" },
  bodyContent: { paddingBottom: 14 },
  previewCard: { flexDirection: "row", alignItems: "center", gap: 14, borderRadius: 16, borderWidth: 1, borderColor: "rgba(132,191,208,0.32)", backgroundColor: "rgba(247,250,252,0.07)", paddingVertical: 12, paddingHorizontal: 14, marginTop: 4 },
  previewMeta: { flex: 1, gap: 8 },
  previewColorRow: { flexDirection: "row", alignItems: "center", gap: 8 },
  previewDot: { width: 16, height: 16, borderRadius: 8, borderWidth: 1, borderColor: "rgba(247,250,252,0.45)" },
  previewValue: { color: PAPER, fontSize: 18, fontWeight: "800", letterSpacing: 0.2 },
  previewLabel: { color: "rgba(247,250,252,0.88)", fontSize: 16, fontWeight: "700", lineHeight: 21 },
  sectionTitle: { color: PAPER, fontSize: 16, fontWeight: "800", marginTop: 18, marginBottom: 10, letterSpacing: 0.2 },
  swatchGrid: { flexDirection: "row", flexWrap: "wrap", gap: 8 },
  swatchCell: { width: "17.5%", alignItems: "center", gap: 5, borderRadius: 12, borderWidth: 1, borderColor: "transparent", paddingVertical: 7 },
  swatchCellSelected: { borderColor: "rgba(34,211,238,0.9)", backgroundColor: "rgba(34,211,238,0.12)" },
  swatch: { width: 38, height: 38, borderRadius: 19, borderWidth: 1, borderColor: "rgba(247,250,252,0.35)" },
  swatchSelected: { borderWidth: 2.5, borderColor: "#22D3EE" },
  swatchName: { color: "rgba(247,250,252,0.82)", fontSize: 13, fontWeight: "700" },
  swatchNameSelected: { color: PAPER, fontWeight: "800" },
  hexRow: { flexDirection: "row", gap: 8, marginTop: 10 },
  hexInput: { flex: 1, minHeight: 40, borderRadius: 10, borderWidth: 1, borderColor: "rgba(132,191,208,0.5)", backgroundColor: "rgba(247,250,252,0.10)", color: PAPER, fontSize: 14, fontWeight: "700", letterSpacing: 1, paddingHorizontal: 12 },
  hexButton: { minHeight: 40, minWidth: 62, borderRadius: 10, alignItems: "center", justifyContent: "center", backgroundColor: "#22D3EE" },
  hexButtonText: { color: INK, fontSize: 13, fontWeight: "800" },
  hexError: { color: "#FF9B9B", fontSize: 10.5, fontWeight: "700", marginTop: 6 },
  scaleRow: { flexDirection: "row", alignItems: "center", gap: 10 },
  stepButton: { width: 56, height: 52, borderRadius: 12, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.6)", backgroundColor: "rgba(247,250,252,0.10)" },
  stepButtonText: { color: PAPER, fontSize: 24, fontWeight: "800", lineHeight: 26 },
  scaleValueBox: { flex: 1, height: 52, borderRadius: 12, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(34,211,238,0.14)", borderWidth: 1, borderColor: "rgba(34,211,238,0.55)" },
  scaleValue: { color: "#E6FBFF", fontSize: 21, fontWeight: "800" },
  scaleHint: { color: "rgba(247,250,252,0.72)", fontSize: 12, fontWeight: "700", marginTop: 1 },
  presetRow: { flexDirection: "row", gap: 8, marginTop: 10 },
  presetChip: { flex: 1, minHeight: 42, borderRadius: 10, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.45)", backgroundColor: "rgba(247,250,252,0.06)" },
  presetChipSelected: { borderColor: "rgba(34,211,238,0.9)", backgroundColor: "rgba(34,211,238,0.2)" },
  presetChipText: { color: "rgba(247,250,252,0.85)", fontSize: 15, fontWeight: "800" },
  presetChipTextSelected: { color: "#E6FBFF" },
  note: { color: "rgba(247,250,252,0.5)", fontSize: 12, fontWeight: "600", lineHeight: 16, marginTop: 14 },
  tipButton: { minHeight: 50, borderRadius: 12, alignItems: "center", justifyContent: "center", borderWidth: 1, borderColor: "rgba(132,191,208,0.55)", backgroundColor: "rgba(247,250,252,0.08)" },
  tipButtonText: { color: PAPER, fontSize: 16, fontWeight: "800" },
  tipHint: { color: "rgba(247,250,252,0.5)", fontSize: 12, fontWeight: "600", lineHeight: 16, marginTop: 6 },
  footer: { width: "100%", paddingTop: 10, gap: 8, alignItems: "center" },
  backButton: { width: "100%", minHeight: 54, borderRadius: 14, alignItems: "center", justifyContent: "center", backgroundColor: "#22D3EE" },
  backButtonText: { color: INK, fontSize: 17, fontWeight: "800" },
  creditRow: { width: "100%", flexDirection: "row", alignItems: "center", justifyContent: "center", paddingTop: 4 },
  credit: { color: "rgba(247,250,252,0.86)", fontSize: 15, fontWeight: "800", letterSpacing: 0.4, textAlign: "center" },
  feedbackButton: { paddingHorizontal: 10, paddingVertical: 6, borderRadius: 10, borderWidth: 1, borderColor: "rgba(34,211,238,0.55)", backgroundColor: "rgba(34,211,238,0.12)" },
  feedbackButtonText: { color: "#E6FBFF", fontSize: 11.5, fontWeight: "700" },
  modalBackdrop: { flex: 1, backgroundColor: "rgba(4,10,18,0.72)", alignItems: "center", justifyContent: "center", paddingHorizontal: 20 },
  modalCard: { width: "100%", maxWidth: 340, borderRadius: 18, borderWidth: 1, borderColor: "rgba(34,211,238,0.7)", backgroundColor: "#112236", padding: 18 },
  modalTitle: { color: PAPER, fontSize: 16, fontWeight: "800", marginBottom: 10 },
  modalInput: { minHeight: 110, borderRadius: 12, borderWidth: 1, borderColor: "rgba(132,191,208,0.45)", backgroundColor: "rgba(247,250,252,0.08)", color: PAPER, fontSize: 13.5, padding: 12 },
  modalActions: { flexDirection: "row", gap: 8, marginTop: 12 },
  modalCancelBtn: { flex: 1, minHeight: 42, borderRadius: 10, alignItems: "center", justifyContent: "center", backgroundColor: "rgba(247,250,252,0.12)" },
  modalCancelText: { color: PAPER, fontSize: 13, fontWeight: "700" },
  modalSubmitBtn: { flex: 1.4, minHeight: 42, borderRadius: 10, alignItems: "center", justifyContent: "center", backgroundColor: "#22D3EE" },
  modalSubmitText: { color: INK, fontSize: 13, fontWeight: "800" },
  pressed: { opacity: 0.75, transform: [{ scale: 0.98 }] },
  disabled: { opacity: 0.4 },
});
