package app.cases;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * AI가 만든 케이스 JSON의 흔한 형식 차이를 읽기 전에 바로잡는다 (단계 6).
 * 내용(약·용량·정답 키)은 바꾸지 않고 형태만 맞춘다: 앞뒤 설명문·코드 펜스 제거, 문자열 칸에 온 객체·배열을
 * 문장으로 펼치기, 소문자 구분값(day, prn, given)을 대문자로. 허용 약물·정답 키 검사는 CaseValidator가 그대로 한다.
 */
final class GeneratedCaseJson {

    /** 문자열이어야 하는 칸 (최상위). */
    private static final List<String> TEXT_FIELDS = List.of("id", "title", "difficulty", "briefing", "sbarReference", "riskTier", "task");

    private GeneratedCaseJson() {
    }

    /** 응답 문자열에서 JSON 객체 부분만 꺼내 형태를 맞춘다. 객체가 없으면 IllegalArgumentException. */
    static JsonObject normalize(String content) {
        String text = content == null ? "" : content;
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IllegalArgumentException("응답에 JSON 객체가 없음");
        String body = text.substring(start, end + 1);
        JsonObject root;
        try {
            root = JsonParser.parseString(body).getAsJsonObject();
        } catch (RuntimeException e) {
            // 글 안 환자 말의 큰따옴표를 이스케이프하지 않은 응답은 따옴표만 고쳐 한 번 더 읽는다 (형식 문제, D41)
            root = parseRepaired(text.substring(start));
        }
        for (String f : TEXT_FIELDS) flattenField(root, f);
        if (root.has("objectives") && root.get("objectives").isJsonPrimitive()) {
            JsonArray a = new JsonArray();
            a.add(root.get("objectives"));
            root.add("objectives", a);
        }
        upper(root, "orders", "type");
        upper(root, "observationLog", "shift");
        if (root.get("modelAnswer") instanceof JsonObject m) {
            for (String f : List.of("observation", "medication", "sbar")) flattenField(m, f);
            if (m.get("observationRecord") instanceof JsonObject o) upperValue(o, "shift");
            if (m.get("medicationRecord") instanceof JsonObject r) upperValue(r, "result");
            if (m.get("sbarReport") instanceof JsonObject sb && sb.get("recommendations") instanceof JsonArray recs) {
                for (JsonElement x : recs) {
                    if (x instanceof JsonObject row) {
                        tidyTime(row);
                        dropRepeatedTime(row);
                    }
                }
            }
        }
        // 글 칸의 LaTeX·마크다운 표시를 뗀다 (D41, 환자 말 인용은 그대로)
        return app.ai.AiText.cleanJson(root).getAsJsonObject();
    }

    /**
     * 형식만 틀린 응답을 고쳐 읽는다 (D41): 환자 말의 큰따옴표를 이스케이프하지 않았거나, 끝의 닫는 괄호가 빠진 경우.
     * 내용은 바꾸지 않는다. 그래도 못 읽으면 원래 오류를 던진다.
     */
    static JsonObject parseRepaired(String fromBrace) {
        String body = fromBrace.substring(0, fromBrace.lastIndexOf('}') + 1);
        RuntimeException first = null;
        for (String candidate : List.of(app.ai.AiClient.escapeInnerQuotes(body), closeBrackets(app.ai.AiClient.escapeInnerQuotes(body)),
                closeBrackets(app.ai.AiClient.escapeInnerQuotes(fromBrace.trim())))) {
            try {
                return JsonParser.parseString(candidate).getAsJsonObject();
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        throw first;
    }

    /** 문자열 밖에서 열린 채 끝난 { [ 를 순서대로 닫는다 (빠진 닫는 괄호 채우기). */
    static String closeBrackets(String json) {
        java.util.ArrayDeque<Character> open = new java.util.ArrayDeque<>();
        boolean inString = false;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (inString) {
                if (ch == '\\') i++;
                else if (ch == '"') inString = false;
                continue;
            }
            if (ch == '"') inString = true;
            else if (ch == '{' || ch == '[') open.push(ch);
            else if ((ch == '}' || ch == ']') && !open.isEmpty()) open.pop();
        }
        if (inString) return json;
        StringBuilder sb = new StringBuilder(json);
        while (!open.isEmpty()) sb.append(open.pop() == '{' ? '}' : ']');
        return sb.toString();
    }

    /** 문자열 칸에 객체·배열이 오면 "키: 값" 줄로 펼친다. */
    private static void flattenField(JsonObject obj, String field) {
        JsonElement e = obj.get(field);
        if (e == null || e.isJsonNull() || e.isJsonPrimitive()) return;
        obj.add(field, new JsonPrimitive(flatten(e)));
    }

    static String flatten(JsonElement e) {
        if (e == null || e.isJsonNull()) return "";
        if (e.isJsonPrimitive()) return e.getAsString();
        List<String> parts = new ArrayList<>();
        if (e.isJsonArray()) {
            for (JsonElement x : e.getAsJsonArray()) parts.add(flatten(x));
        } else {
            for (Map.Entry<String, JsonElement> x : e.getAsJsonObject().entrySet()) {
                parts.add(x.getKey() + ": " + flatten(x.getValue()));
            }
        }
        return String.join("\n", parts);
    }

    /**
     * R 행 time에 시각과 함께 붙은 말을 뗀다 (D43, 형식): "다음날 13:30" → "13:30", "9:00" → "09:00".
     * 시각이 하나만 있을 때만 바꾸고, 시각이 없거나 둘 이상이면 그대로 두어 검사기가 알린다.
     */
    static void tidyTime(JsonObject row) {
        if (!(row.get("time") instanceof JsonPrimitive t) || !t.isString()) return;
        var m = java.util.regex.Pattern.compile("(?<!\\d)([01]?\\d|2[0-3]):([0-5]\\d)(?!\\d)").matcher(t.getAsString());
        if (!m.find()) return;
        String hhmm = String.format("%02d:%s", Integer.parseInt(m.group(1)), m.group(2));
        if (m.find()) return;
        row.addProperty("time", hhmm);
    }

    /**
     * R 행 중재 글 맨 앞의 시각이 time과 같으면 뗀다 (D40). "18:30" + "18:30 탄산리튬 투약 확인" → "탄산리튬 투약 확인".
     * 시각이 다르면 내용이므로 그대로 둔다.
     */
    static void dropRepeatedTime(JsonObject row) {
        if (!(row.get("time") instanceof JsonPrimitive t) || !(row.get("intervention") instanceof JsonPrimitive i) || !i.isString()) return;
        row.addProperty("intervention", app.domain.SbarRecommendation.withoutLeadingTime(t.getAsString(), i.getAsString()));
    }

    /** 배열 안 객체들의 구분값을 대문자로. */
    private static void upper(JsonObject root, String arrayField, String valueField) {
        if (!(root.get(arrayField) instanceof JsonArray arr)) return;
        for (JsonElement x : arr) {
            if (x instanceof JsonObject o) upperValue(o, valueField);
        }
    }

    private static void upperValue(JsonObject o, String field) {
        if (o.get(field) instanceof JsonPrimitive p && p.isString()) {
            o.addProperty(field, p.getAsString().trim().toUpperCase(Locale.ROOT));
        }
    }
}
