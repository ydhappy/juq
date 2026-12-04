import { StyleSheet, View } from "react-native";
import Svg, { Circle, G, Line, Text as SvgText } from "react-native-svg";

import { wrapAngle } from "@/lib/protractor-math";

type Point = { x: number; y: number };

interface ProtractorOverlayProps {
  center: Point;
  size: number;
  /** Three slots in fixed order: 1 red, 2 blue, 3 green. `null` means the slot is empty. */
  angles: (number | null)[];
}

const INK = "#F7FAFC";
export const READING_COLORS = ["#FF4D4F", "#2E7CF6", "#22C55E"] as const;

function pointAt(cx: number, cy: number, radius: number, angle: number) {
  const radians = (angle * Math.PI) / 180;
  return { x: cx + radius * Math.sin(radians), y: cy - radius * Math.cos(radians) };
}

export function ProtractorOverlay({ center, size, angles }: ProtractorOverlayProps) {
  const radius = size / 2;
  const centerRadius = Math.max(7, size * 0.035);
  const ticks = Array.from({ length: 72 }, (_, index) => index * 5);
  const labels = Array.from({ length: 12 }, (_, index) => index * 30);
  const slots = angles.slice(0, 3);

  return (
    <View pointerEvents="none" style={[styles.overlay, { left: center.x - radius, top: center.y - radius, width: size, height: size }]}>
      <Svg width={size} height={size} viewBox={`0 0 ${size} ${size}`}>
        <Circle cx={radius} cy={radius} r={radius - 3} fill="transparent" stroke="rgba(247,250,252,0.92)" strokeWidth={2.2} />
        {ticks.map((angle) => {
          const isMajor = angle % 30 === 0;
          const isMedium = angle % 10 === 0;
          const outer = pointAt(radius, radius, radius - 5, angle);
          const inner = pointAt(radius, radius, radius - (isMajor ? 20 : isMedium ? 14 : 9), angle);
          return <Line key={`tick-${angle}`} x1={outer.x} y1={outer.y} x2={inner.x} y2={inner.y} stroke={INK} strokeWidth={isMajor ? 1.5 : isMedium ? 1 : 0.6} strokeOpacity={isMajor ? 0.96 : 0.68} />;
        })}
        {labels.map((angle) => {
          const label = pointAt(radius, radius, radius * 0.77, angle);
          return <SvgText key={`label-${angle}`} x={label.x} y={label.y + 4} fill={INK} fontSize={Math.max(10, size * 0.052)} fontWeight="700" textAnchor="middle">{wrapAngle(angle)}°</SvgText>;
        })}
        {[{ angle: 0, label: "N" }, { angle: 90, label: "E" }, { angle: 180, label: "S" }, { angle: 270, label: "W" }].map((direction) => {
          const label = pointAt(radius, radius, radius * 0.57, direction.angle);
          return <SvgText key={direction.label} x={label.x} y={label.y + 3} fill="#00C2D1" fontSize={Math.max(8, size * 0.035)} fontWeight="800" textAnchor="middle">{direction.label}</SvgText>;
        })}
        {slots.map((angle, index) => {
          if (angle === null) return null;
          const color = READING_COLORS[index];
          const end = pointAt(radius, radius, radius * 0.88, angle);
          const number = pointAt(radius, radius, radius * 0.7, angle);
          return (
            <G key={`reading-${index}`}>
              <Line x1={radius} y1={radius} x2={end.x} y2={end.y} stroke={color} strokeWidth={3} strokeLinecap="round" />
              <SvgText x={number.x} y={number.y + 4} fill={color} fontSize={Math.max(10, size * 0.045)} fontWeight="800" textAnchor="middle">{index + 1}</SvgText>
              <Circle cx={end.x} cy={end.y} r={Math.max(4, size * 0.024)} fill={color} stroke="#FFFFFF" strokeWidth={1.4} />
            </G>
          );
        })}
        <Circle cx={radius} cy={radius} r={centerRadius} fill="transparent" stroke="rgba(247,250,252,0.88)" strokeWidth={1.3} />
      </Svg>
    </View>
  );
}

const styles = StyleSheet.create({ overlay: { position: "absolute", elevation: 3 } });
