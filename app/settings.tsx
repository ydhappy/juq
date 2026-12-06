import { useRouter } from "expo-router";
import { useCallback, useEffect, useMemo, useState } from "react";
import { BackHandler, Linking, Modal, Platform, Pressable, ScrollView, StyleSheet, Text, TextInput, View } from "react-native";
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
const PALETTE: string[] = [
  "#F7FAFC",
  "#111827",
  "#1E3A8A",
  "#EC4899",
  "#F97316",
  "#FACC15",
  "#14B8A6",
  "#00D6E6",
  "#F59E0B",
  "#A855F7",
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
  const [loaded, setLoaded] = useState(false);
  const [feedbackOpen, setFeedbackOpen] = useState(false);
  const [feedbackText, setFeedbackText] = useState("");
  const [feedbackError, setFeedbackError] = useState<string | null>(null);

  useEffect(() => {
    let mounted = true;
    void getOverlaySettings().then((stored) => {
      if (!mounted) return;
      setSettings(stored);
      setLoaded(true);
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

  const submitFeedback = useCallback(async () => {
    const trimmed = feedbackText.trim();
    if (!trimmed) {
      setFeedbackError("내용을 입력해 주세요.");
      return;
    }
    const now = new Date();
    const pad = (n: number) => String(n).padStart(2, "0");
    const stamp = `${now.getFullYear()}${pad(now.getMonth() + 1)}${pad(now.getDate())}-${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())}`;
    const filename = `feedback/msg-${stamp}.txt`;
    const body = `${trimmed}\n\n---\n작성 시각: ${now.toISOString()}\n버전: 3.6.3\n`;
    const url = `https://github.com/ydhappy/juq/new/main?filename=${encodeURIComponent(filename)}&value=${encodeURIComponent(body)}`;
    try {
      await Linking.openURL(url);
      setFeedbackText("");
      setFeedbackError(null);
      setFeedbackOpen(false);
    } catch {
      setFeedbackError("GitHub 페이지를 열 수 없습니다.");
    }
  }, [feedbackText]);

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
            {PALETTE.map((colorValue) => {
              const selected = colorValue.toUpperCase() === settings.accentColor.toUpperCase();
              return (
                <Pressable
                  key={colorValue}
                  onPress={() => pickColor(colorValue)}
                  style={({ pressed }) => [styles.swatchCell, selected && styles.swatchCellSelected, pressed && styles.pressed]}
                >
                  <View style={[styles.swatch, { backgroundColor: colorValue }, selected && styles.swatchSelected]} />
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

          <Text style={styles.note}>
            {loaded
              ? "설정은 누르는 즉시 저장됩니다. '오버레이로 돌아가기'를 누르면 바뀐 설정으로 오버레이가 다시 나타나고, ✕를 누르면 앱이 완전히 종료됩니다."
              : "저장된 설정을 불러오는 중입니다…"}
          </Text>
        </ScrollView>

        <View style={styles.footer}>
          <Pressable onPress={() => void leave()} style={({ pressed }) => [styles.backButton, pressed && styles.pressed]}>
            <Text style={styles.backButtonText}>오버레이로 돌아가기</Text>
          </Pressable>
          <View style={styles.creditRow}>
            <Text style={styles.credit}>제작자: yudami{Platform.OS === "web" ? " · 웹 미리보기" : ""}</Text>
            <Pressable
              onPress={() => {
                setFeedbackError(null);
                setFeedbackOpen(true);
              }}
              style={({ pressed }) => [styles.feedbackButton, pressed && styles.pressed]}
            >
              <Text style={styles.feedbackButtonText}>제작자에게 하고 싶은 말</Text>
            </Pressable>
          </View>
        </View>
      </View>

      <Modal visible={feedbackOpen} transparent animationType="fade" onRequestClose={() => setFeedbackOpen(false)}>
        <View style={styles.modalBackdrop}>
          <View style={styles.modalCard}>
            <Text style={styles.modalTitle}>제작자에게 하고 싶은 말</Text>
            <TextInput
              value={feedbackText}
              onChangeText={(v) => {
                setFeedbackText(v);
                setFeedbackError(null);
              }}
              placeholder="의견이나 요청 사항을 적어 주세요."
              placeholderTextColor="#7A8A99"
              multiline
              textAlignVertical="top"
              style={styles.modalInput}
            />
            {feedbackError ? <Text style={styles.hexError}>{feedbackError}</Text> : null}
            <View style={styles.modalActions}>
              <Pressable onPress={() => setFeedbackOpen(false)} style={({ pressed }) => [styles.modalCancelBtn, pressed && styles.pressed]}>
                <Text style={styles.modalCancelText}>취소</Text>
              </Pressable>
              <Pressable onPress={() => void submitFeedback()} style={({ pressed }) => [styles.modalSubmitBtn, pressed && styles.pressed]}>
                <Text style={styles.modalSubmitText}>GitHub .txt 저장</Text>
              </Pressable>
            </View>
          </View>
        </View>
      </Modal>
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
  creditRow: { width: "100%", flexDirection: "row", alignItems: "center", justifyContent: "space-between", paddingTop: 4 },
  credit: { color: "rgba(247,250,252,0.82)", fontSize: 14, fontWeight: "800", letterSpacing: 0.4 },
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
