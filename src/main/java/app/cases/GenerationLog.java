package app.cases;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * AI 케이스 생성 기록 (D41). 시도마다 걸린 시간·응답 길이(글자 수)·불합격 이유를 한 줄씩 남긴다.
 * 키와 지시문(프롬프트) 원문, 응답 원문은 남기지 않는다. 불합격 이유는 검사기 문구를 앞부분만 줄여 쓴다.
 * 파일: ~/.nursing-chart-trainer/logs/case-generation.log (기록에 실패해도 생성은 계속한다).
 */
public interface GenerationLog {

    /** 한 줄을 남긴다. */
    void write(String line);

    /** 아무것도 남기지 않는 기록 (테스트·기본값) */
    GenerationLog NONE = line -> { };

    /** 불합격 이유 한 건의 최대 글자 수 */
    int REASON_MAX = 120;
    /** 한 줄에 남기는 불합격 이유 최대 개수 */
    int REASONS_MAX = 6;

    /** 파일에 덧붙여 쓰는 기록 */
    static GenerationLog file(Path file) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        return line -> {
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, LocalDateTime.now().format(fmt) + " " + line + System.lineSeparator(),
                        StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException | RuntimeException e) {
                // 기록 실패는 무시한다 (생성에는 영향 없음)
            }
        };
    }

    /** 시도 한 번의 기록 줄: "시도 2/5 | 81.2초 | 응답 9812자 | 불합격 3건: …" */
    static String attemptLine(int attempt, int max, long millis, int chars, List<String> problems) {
        StringBuilder sb = new StringBuilder("시도 ").append(attempt).append('/').append(max)
                .append(" | ").append(String.format("%.1f", millis / 1000.0)).append("초")
                .append(" | 응답 ").append(chars < 0 ? "-" : chars + "자");
        if (problems.isEmpty()) return sb.append(" | 통과").toString();
        sb.append(" | 불합격 ").append(problems.size()).append("건: ");
        for (int i = 0; i < Math.min(REASONS_MAX, problems.size()); i++) {
            if (i > 0) sb.append(" / ");
            sb.append(shorten(problems.get(i)));
        }
        return sb.toString();
    }

    /** 이유 한 건을 한 줄로 줄인다 (줄바꿈 제거, 앞부분만). */
    static String shorten(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > REASON_MAX ? t.substring(0, REASON_MAX) + "…" : t;
    }
}
