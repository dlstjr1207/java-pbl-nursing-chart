package app.domain;

/**
 * SBAR의 R(권고) 행 1개. 시각과 중재를 가진다 (R9).
 *
 * @param time         중재 시각 (HH:mm)
 * @param intervention 중재 내용
 */
public record SbarRecommendation(String time, String intervention) {

    /** 글 맨 앞의 시각(HH:mm, 뒤에 공백·쉼표·'에' 등)이 time과 같으면 떼어 낸 글 */
    public static String withoutLeadingTime(String time, String text) {
        if (time == null || text == null) return text;
        String t = time.strip();
        String s = text.strip();
        if (t.isEmpty() || !s.startsWith(t)) return text;
        String rest = s.substring(t.length());
        if (!rest.isEmpty() && Character.isDigit(rest.charAt(0))) return text; // 18:300 같은 다른 값
        rest = rest.replaceFirst("^(\\s*[,，:]\\s*|\\s*에\\s+|\\s+)", "");
        return rest.isEmpty() ? text : rest;
    }
}

