import SettingsScreen from "@/app/settings";

/**
 * v3.5.4: 실행 화면 삭제 — 기본 실행은 네이티브 MainActivity가 즉시 오버레이만 띄우고 뒤로 내려가며,
 * 오버레이를 띄울 수 없거나 설정으로 들어온 경우에만 곧바로 설정 화면을 표시한다.
 * (중복 실행 방지를 위해 JS 포그라운드 자동 시작은 제거함)
 */
export default function HomeScreen() {
  return <SettingsScreen />;
}
