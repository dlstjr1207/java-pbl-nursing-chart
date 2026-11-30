package app.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI가 쓴 글을 화면에 보이기 전에 정리한다 (D41). 해설·AI 케이스 글에 섞여 오는 LaTeX 기호와 마크다운 표시를 떼어
 * 일반 글로 만든다. 큰따옴표 안(환자 말 인용)은 건드리지 않는다. 저장된 원문은 바꾸지 않고 보일 때만 정리한다.
 * 예: "VAS 8 $\rightarrow$ 2" → "VAS 8 → 2", "**재평가**" → "재평가".
 */
public final class AiText {

    private AiText() {
    }

    /** LaTeX 명령 → 글자 (긴 것부터: \leftarrow가 \le보다 먼저) */
    private static final String[][] LATEX = {
            {"rightarrow", "→"}, {"Rightarrow", "⇒"}, {"leftarrow", "←"}, {"approx", "≈"}, {"times", "×"},
            {"geq", "≥"}, {"leq", "≤"}, {"to", "→"}, {"ge", "≥"}, {"le", "≤"},
    };
    /** 큰따옴표로 감싼 부분 (환자 말 인용) */
    private static final Pattern QUOTED = Pattern.compile("\"[^\"]*\"|“[^”]*”");

    /** 글 하나를 정리한다. null이면 null. */
    public static String clean(String text) {
        if (text == null || text.isEmpty()) return text;
        StringBuilder out = new StringBuilder(text.length());
        Matcher m = QUOTED.matcher(text);
        int last = 0;
        while (m.find()) {
            out.append(cleanPlain(text.substring(last, m.start()))).append(m.group());
            last = m.end();
        }
        out.append(cleanPlain(text.substring(last)));
        return out.toString();
    }

    /** 따옴표 밖 글 정리 */
    private static String cleanPlain(String s) {
        if (s.isEmpty()) return s;
        String t = s;
        // JSON에서 역슬래시를 이스케이프하지 않아 \t·\r로 읽힌 경우(\to, \rightarrow, \times)도 되돌린다
        t = t.replace("\r" + "ightarrow", "→").replace("\t" + "imes", "×");
        t = t.replaceAll("\t" + "o(?![A-Za-z])", "→");
        for (String[] r : LATEX) {
            t = t.replaceAll("\\\\" + r[0] + "(?![A-Za-z])", Matcher.quoteReplacement(r[1]));
        }
        // 남은 $…$는 $만 뗀다 (예: $x$ → x, $→$ → →)
        t = t.replaceAll("\\$([^$\\n]{1,80})\\$", "$1");
        // 마크다운: 굵게·기울임·코드 표시·줄 앞 제목 표시
        t = t.replaceAll("\\*\\*(.+?)\\*\\*", "$1");
        t = t.replaceAll("__(.+?)__", "$1");
        t = t.replaceAll("(?<![\\p{L}\\p{N}*])\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*(?![\\p{L}\\p{N}*])", "$1");
        t = t.replace("`", "");
        t = t.replaceAll("(?m)^\\s{0,3}#{1,6}\\s+", "");
        return t;
    }

    /** 케이스의 모든 글 칸을 정리한 사본 (예전 AI 케이스를 다시 열 때, 저장된 원문은 그대로). null이면 null. */
    public static app.domain.PatientCase cleanCase(app.domain.PatientCase c) {
        if (c == null) return null;
        var gson = app.domain.DomainJson.gson();
        return gson.fromJson(cleanJson(gson.toJsonTree(c)), app.domain.PatientCase.class);
    }

    /** JSON 글 안의 모든 문자열 값을 정리한 사본 (AI 케이스 전체 정리에 쓴다). */
    public static JsonElement cleanJson(JsonElement e) {
        if (e == null || e.isJsonNull()) return e;
        if (e.isJsonPrimitive()) {
            JsonPrimitive p = e.getAsJsonPrimitive();
            return p.isString() ? new JsonPrimitive(clean(p.getAsString())) : p;
        }
        if (e.isJsonArray()) {
            JsonArray out = new JsonArray();
            for (JsonElement x : e.getAsJsonArray()) out.add(cleanJson(x));
            return out;
        }
        JsonObject out = new JsonObject();
        for (var en : e.getAsJsonObject().entrySet()) out.add(en.getKey(), cleanJson(en.getValue()));
        return out;
    }
}
