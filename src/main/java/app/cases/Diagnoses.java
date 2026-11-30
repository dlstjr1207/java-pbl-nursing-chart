package app.cases;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * AI 케이스 생성의 진단 목록 (D43). 진단별 나이 범위·사건 틀·정규약·PRN 약은 데이터 파일 {@code cases/diagnoses.json}에 둔다.
 * 약은 허가 효능효과에 그 질환이 있는 것만 넣었다(D42 조사). 옛 이름·다른 표기(aliases)는 같은 질환으로 본다.
 */
public final class Diagnoses {

    /** 데이터 파일 경로 (클래스패스) */
    public static final String RESOURCE = "/cases/diagnoses.json";
    /** 사건 틀: 불안·초조 → 중재 → PRN → 재평가 */
    public static final String FRAME_PRN = "PRN";
    /** 사건 틀: 관찰 중심, 근무 중 정규 투약 1건을 R7로 채점 */
    public static final String FRAME_OBSERVATION = "OBSERVATION";

    /** 진단에 쓰는 정규약 (진단별 1일 용량 범위·함께 처방해야 하는 약) */
    public record RegularDrug(String drug, Double minDailyDose, Double maxDailyDose, List<String> requires, String note) {
        public RegularDrug {
            requires = requires == null ? List.of() : List.copyOf(requires);
        }
    }

    /** 진단 하나 */
    public record Diagnosis(String name, List<String> aliases, String frame, Integer minAge, Integer maxAge,
                            List<RegularDrug> regular, List<String> prn, String note, Boolean generate) {
        public Diagnosis {
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            regular = regular == null ? List.of() : List.copyOf(regular);
            prn = prn == null ? List.of() : List.copyOf(prn);
        }

        /** AI 생성에서 고를 수 있는지 (false면 데이터만 둔다, 예: 통과하지 못한 진단) */
        public boolean generatable() {
            return !Boolean.FALSE.equals(generate);
        }

        /** 관찰 중심 틀인지 */
        public boolean observation() {
            return FRAME_OBSERVATION.equals(frame);
        }

        /** 이름이나 옛 이름·다른 표기와 같은지 (띄어쓰기 무시, 뒤의 괄호 세부 유형은 뗌: 조현정동장애(양극형) → 조현정동장애) */
        public boolean named(String s) {
            if (s == null) return false;
            String t = squash(s.replaceAll("\\s*\\([^()]*\\)\\s*$", ""));
            return squash(name).equals(t) || aliases.stream().anyMatch(a -> squash(a).equals(t));
        }

        /** 정규약 항목 (없으면 빈 값) */
        public Optional<RegularDrug> regularFor(AllowedDrug d) {
            return regular.stream().filter(r -> r.drug().equalsIgnoreCase(d.name())).findFirst();
        }

        /** PRN으로 쓸 수 있는지 */
        public boolean prnAllows(AllowedDrug d) {
            return prn.stream().anyMatch(x -> x.equalsIgnoreCase(d.name()));
        }

        /** 이 진단에 쓰는 약 이름 (정규·PRN) */
        public List<String> drugNames() {
            List<String> out = new java.util.ArrayList<>(regular.stream().map(RegularDrug::drug).toList());
            out.addAll(prn);
            return out;
        }
    }

    private record FileBody(List<Diagnosis> diagnoses) {}

    private final List<Diagnosis> all;

    public Diagnoses(List<Diagnosis> all) {
        this.all = List.copyOf(all);
    }

    /** 클래스패스의 데이터 파일을 읽는다. */
    public static Diagnoses load() {
        try (InputStream in = Diagnoses.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("진단 파일이 없습니다: " + RESOURCE);
            FileBody b = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), FileBody.class);
            return new Diagnoses(b == null || b.diagnoses() == null ? List.of() : b.diagnoses());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<Diagnosis> all() {
        return all;
    }

    /** AI 생성에서 고르는 진단 이름 (generate가 false인 진단은 뺀다) */
    public List<String> names() {
        return all.stream().filter(Diagnosis::generatable).map(Diagnosis::name).toList();
    }

    /** 이름이나 옛 이름으로 찾는다 */
    public Optional<Diagnosis> find(String name) {
        return all.stream().filter(d -> d.named(name)).findFirst();
    }

    /** 옛 이름·다른 표기를 지금 이름으로 바꾼다 (모르는 이름과 지금 이름(세부 유형 괄호 포함)은 그대로) */
    public String currentName(String name) {
        var d = find(name);
        if (d.isEmpty() || name.replaceAll("\\s+", "").startsWith(d.get().name().replaceAll("\\s+", ""))) return name;
        return d.get().name();
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }
}
