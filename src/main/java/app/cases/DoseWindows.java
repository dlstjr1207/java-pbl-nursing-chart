package app.cases;

import java.util.Map;

/**
 * 투약 시간대 (D43). 허가 용법의 '취침 전', '아침 식사 중', '오전' 같은 시각 조건을 병동 시각 범위로 바꾼다.
 * 식사 시간대는 D34(교육용 병동 일과 가정)와 같고, 오전은 06:30~12:00, 취침 전은 21:00~22:30(교육용 병동 일과 가정, 확인 필요)이다.
 */
public final class DoseWindows {

    /** 시간대 이름 → [시작 분, 끝 분, 한국어 이름] */
    public record Window(int start, int end, String label) {
        public boolean contains(int minutes) {
            return minutes >= start && minutes <= end;
        }

        public String range() {
            return hhmm(start) + "~" + hhmm(end);
        }
    }

    public static final Map<String, Window> ALL = Map.of(
            "BREAKFAST", new Window(6 * 60 + 30, 9 * 60, "아침 식사"),
            "LUNCH", new Window(11 * 60, 13 * 60 + 30, "점심(정오)"),
            "DINNER", new Window(17 * 60, 19 * 60 + 30, "저녁 식사"),
            "MORNING", new Window(6 * 60 + 30, 12 * 60, "오전"),
            "BEDTIME", new Window(21 * 60, 22 * 60 + 30, "취침 전"));

    private DoseWindows() {
    }

    /** 이름으로 찾기 (없으면 null) */
    public static Window get(String name) {
        return name == null ? null : ALL.get(name);
    }

    static String hhmm(int m) {
        return String.format("%02d:%02d", m / 60, m % 60);
    }

    static int minutes(String hhmm) {
        return Integer.parseInt(hhmm.substring(0, 2)) * 60 + Integer.parseInt(hhmm.substring(3, 5));
    }
}
