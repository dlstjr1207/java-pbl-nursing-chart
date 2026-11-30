package app.cases;

import app.ai.AiClient;
import app.domain.Attempt;
import app.domain.CaseSource;
import app.domain.DomainJson;
import app.domain.PatientCase;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * AI로 가상 환자 케이스를 만든다 (F-14, D20, D24, S9).
 * AI가 만든 JSON을 {@link CaseValidator}로 검사해 통과한 것만 쓰고, 위반이면 이유를 알려 다시 요청한다(한도까지).
 * 키가 없거나 허용 약물 목록이 비어 있거나 한도를 넘기면 AI 없이 기본 케이스(PC-01, 없으면 DEMO)로 되돌린다.
 * 사건 유형은 환자케이스 문서의 첫 도입 유형(불안 증가 → PRN 투약 → 재평가)만 쓴다. 점수에는 관여하지 않는다.
 */
public class CaseGenerator {

    /** 기본 케이스 ID (PC-01이 없으면 DEMO). */
    public static final String FIXED_ID = "PC-01";
    public static final String DEMO_ID = "demo";
    /** 첫 도입 사건 유형 */
    public static final String EVENT_ANXIETY_PRN = "불안 증가 → PRN 투약 → 재평가";
    /** 재생성 기본 한도(첫 요청 포함 총 시도 횟수) */
    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    /**
     * 생성 결과.
     *
     * @param patientCase 실습에 쓸 케이스 (생성 성공이면 AI 케이스, 아니면 기본 케이스)
     * @param generated   AI 생성 케이스를 쓰는지
     * @param message     화면에 보일 안내 (실패 이유 포함)
     * @param problems    마지막 시도의 위반 목록 (성공이면 빈 목록)
     */
    public record Result(PatientCase patientCase, boolean generated, String message, List<String> problems, String situationId) {
        public Result(PatientCase patientCase, boolean generated, String message, List<String> problems) {
            this(patientCase, generated, message, problems, null);
        }
    }

    /**
     * 같은 사용자가 최근에 만든 AI 환자 (D41). 최근 상황 유형은 피하고, 최근 케이스와 행동·환자 말이 많이 겹치면 거부한다.
     *
     * @param recentSituationIds 최근 상황 유형 코드 (최근 것이 앞)
     * @param recentCases        최근 케이스 (반복 검사)
     */
    public record History(List<String> recentSituationIds, List<PatientCase> recentCases) {
        public static final History EMPTY = new History(List.of(), List.of());

        public History {
            recentSituationIds = recentSituationIds == null ? List.of() : List.copyOf(recentSituationIds);
            recentCases = recentCases == null ? List.of() : recentCases.stream().filter(java.util.Objects::nonNull).toList();
        }
    }

    private final AiClient ai;
    private final CaseValidator validator;
    private final CaseLoader loader;
    private final int maxAttempts;
    /** 매번 다른 환자를 만들도록 요청 조건(성별·나이·사건 장소)을 고르는 난수. 테스트에서는 고정 시드. */
    private final java.util.Random random;
    /** AI 호출이 실패한 뒤 다음 시도까지 쉬는 시간 (밀리초) */
    static final long FAILURE_PAUSE_MS = 10_000;
    /** 쉬기 (테스트에서는 바로 넘어간다) */
    private java.util.function.LongConsumer pause = ms -> {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    };

    /** 쉬는 방법을 바꾼다 (테스트용). */
    CaseGenerator withPause(java.util.function.LongConsumer pause) {
        this.pause = pause;
        return this;
    }

    /** 생성 기록 (시도별 시간·응답 길이·불합격 이유, D41) */
    private GenerationLog log = GenerationLog.NONE;
    /** 이번 요청의 진단 (기록용) */
    private String plannedDiagnosis;
    /** 진단 목록 (데이터 파일, D43) */
    private Diagnoses diagnoses = Diagnoses.load();
    /** 이번 요청의 진단 (나이 범위·틀·쓸 약) */
    private Diagnoses.Diagnosis plannedDx;
    /** 관찰 중심 틀의 정규 투약 시각 */
    private String plannedMedTime;
    /** 상황 유형 목록 (데이터 파일, D41) */
    private Situations situations = Situations.load();
    /** 이번 요청의 상황 유형과 근무 */
    private Situations.Situation plannedSituation;
    private app.domain.Shift plannedShift;
    /** 이 실행에서 최근에 쓴 상황 유형과 만든 케이스 (사용자 기록이 없을 때도 반복을 피한다) */
    private final java.util.ArrayDeque<String> recentSituations = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<PatientCase> recentCases = new java.util.ArrayDeque<>();

    /** 생성 시각 (케이스 ID에 쓴다). 테스트에서 고정할 수 있다. */
    private java.util.function.Supplier<java.time.LocalDateTime> clock = java.time.LocalDateTime::now;
    /** 이 실행에서 마지막으로 붙인 ID (같은 분에 또 만들면 뒤에 -2, -3을 붙인다). */
    private static String lastId;
    private static int sameMinuteCount;
    private static final java.time.format.DateTimeFormatter ID_FMT =
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");

    /** 사건 장소 후보 (병동 안의 장소, 임상 값 아님). */
    static final List<String> PLACES = List.of("데이룸", "복도", "병실", "간호사실 앞", "식당", "면회실 앞", "샤워실 앞", "프로그램실");
    /** 이름 성씨 후보 (매번 다른 성을 제안해 같은 성이 반복되지 않게 한다, 임상 값 아님). */
    static final List<String> SURNAMES = List.of("김", "이", "박", "최", "정", "강", "조", "윤", "장", "임", "한", "오",
            "서", "신", "권", "황", "안", "송", "류", "홍");
    /** 이 실행에서 최근에 만든 환자의 이름·성·사건 장소 (다음 생성에서 피한다). */
    private final java.util.ArrayDeque<String> recentNames = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<String> recentSurnames = new java.util.ArrayDeque<>();
    /** 실제로 만든 케이스의 장소 (거부 기준) */
    private final java.util.ArrayDeque<String> recentPlaces = new java.util.ArrayDeque<>();
    /** 요청할 때 제안한 장소 (다음 제안에서 피한다) */
    private final java.util.ArrayDeque<String> requestedPlaces = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<String> recentRooms = new java.util.ArrayDeque<>();
    private final java.util.ArrayDeque<String> recentDiagnoses = new java.util.ArrayDeque<>();
    /** 진단 후보 (데이터 파일 cases/diagnoses.json, D43: 허가 효능효과에 그 질환이 있는 약이 있는 진단만) */
    static final List<String> DIAGNOSES = Diagnoses.load().names();
    private static final int RECENT_MAX = 3;

    /** 근무 날짜를 고르는 해 (D38: 2026년 안에서 무작위) */
    static final int SHIFT_YEAR = 2026;
    /** 입원 일수 범위 (D38: 3~30일 무작위, 입원한 날이 1일째) */
    static final int MIN_HOSPITAL_DAY = 3;
    static final int MAX_HOSPITAL_DAY = 30;
    /** 이번 요청에서 프로그램이 정한 근무 날짜와 입원 일수 (conditions()가 정하고 결과에 덮어쓴다) */
    private java.time.LocalDate plannedShiftDate;
    private Integer plannedHospitalDay;

    /** 생성 환자 나이 범위 */
    static final int MIN_AGE = 20;
    static final int MAX_AGE = 60;

    public CaseGenerator(AiClient ai, CaseValidator validator, CaseLoader loader, int maxAttempts) {
        this(ai, validator, loader, maxAttempts, new java.util.Random());
    }

    public CaseGenerator(AiClient ai, CaseValidator validator, CaseLoader loader, int maxAttempts, java.util.Random random) {
        this.ai = ai;
        this.validator = validator;
        this.loader = loader;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.random = random;
    }

    /** 생성 시각을 정한다 (테스트용). */
    CaseGenerator withClock(java.util.function.Supplier<java.time.LocalDateTime> clock) {
        this.clock = clock;
        return this;
    }

    /**
     * 생성 케이스 ID. AI가 아니라 프로그램이 생성 시각으로 붙인다 (예: GEN-20261123-1530).
     * 같은 분에 다시 만들면 GEN-20261123-1530-2처럼 번호를 붙여 과거 기록에서 서로 구분되게 한다.
     */
    String newCaseId() {
        String base = "GEN-" + clock.get().format(ID_FMT);
        synchronized (CaseGenerator.class) {
            if (base.equals(lastId)) {
                sameMinuteCount++;
                return base + "-" + sameMinuteCount;
            }
            lastId = base;
            sameMinuteCount = 1;
            return base;
        }
    }

    /** AI 키가 있고 허용 약물 목록이 채워져 있어 생성을 쓸 수 있는지 (D26). */
    public boolean available() {
        return ai.isEnabled() && validator.generationAvailable();
    }

    /** 생성을 쓸 수 없는 이유 (쓸 수 있으면 빈 문자열). */
    public String unavailableReason() {
        if (!ai.isEnabled()) return "AI 키가 설정되지 않아 케이스를 생성할 수 없습니다(메뉴 설정 > AI 서버 주소에서 연결할 수 있습니다). 기본 케이스로 실습합니다.";
        if (!validator.generationAvailable()) return "허용 약물 목록이 비어 있어 케이스를 생성할 수 없습니다. 기본 케이스로 실습합니다.";
        return "";
    }

    /** 첫 도입 유형으로 케이스를 만든다. 실패하면 기본 케이스를 돌려준다. */
    public Result generate() {
        return generate(n -> { });
    }

    /** 총 시도 횟수 (첫 요청 포함) */
    public int maxAttempts() {
        return maxAttempts;
    }

    /**
     * 케이스를 만든다. 매 시도를 시작할 때 onAttempt에 몇 번째 시도인지(1부터) 알려 화면에 "생성 중 (n/5)"를 보이게 한다.
     */
    public Result generate(java.util.function.IntConsumer onAttempt) {
        return generate(onAttempt, History.EMPTY);
    }

    /** 상황 유형 목록을 바꾼다 (테스트용). */
    CaseGenerator withSituations(Situations s) {
        this.situations = s;
        return this;
    }

    /**
     * 같은 사용자의 최근 기록(history)을 보고 케이스를 만든다 (D41). 미리 만들기와 버튼 생성이 겹치지 않게 한 번에 하나만 만든다.
     */
    public synchronized Result generate(java.util.function.IntConsumer onAttempt, History history) {
        if (!available()) {
            return fallback(unavailableReason(), List.of());
        }
        History h = history == null ? History.EMPTY : history;
        List<String> problems = List.of();
        String previous = null; // 검사에 걸린 직전 케이스(JSON). 다시 요청할 때 이것을 고치게 한다
        String conditions = conditions(h);
        List<PatientCase> recent = new ArrayList<>(h.recentCases());
        recent.addAll(recentCases);
        long start = System.currentTimeMillis();
        log.write("생성 시작 | " + plannedSummary());
        List<String> lastProblems = null;
        for (int i = 1; i <= maxAttempts; i++) {
            // 고쳐 달라고 해도 같은 문제가 두 번 이어지면(같은 응답 반복) 조건을 새로 뽑아 처음부터 만든다 (D41)
            if (i > 1 && previous != null && problems.equals(lastProblems)) {
                conditions = conditions(h);
                previous = null;
                problems = List.of();
                log.write("같은 문제 반복 → 조건을 새로 뽑아 처음부터 | " + plannedSummary());
            }
            lastProblems = problems;
            onAttempt.accept(i);
            long t0 = System.currentTimeMillis();
            String content;
            try {
                content = ai.complete(systemPrompt(), userPrompt(conditions, problems, previous));
            } catch (IOException e) {
                problems = List.of("AI 호출 실패");
                // 실패 이유(HTTP 상태 등, 키·본문 없음)를 남기고, 잠깐 쉰 뒤 다시 시도한다 (일시 오류에 시도를 한꺼번에 쓰지 않게)
                log.write(GenerationLog.attemptLine(i, maxAttempts, System.currentTimeMillis() - t0, -1,
                        List.of("AI 호출 실패: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()))));
                if (i < maxAttempts) pause.accept(FAILURE_PAUSE_MS);
                continue;
            }
            PatientCase c;
            try {
                c = repairSbarKey(tidyKeyEndings(withCurrentDiagnosis(withPlannedDates(parse(content)))));
            } catch (RuntimeException e) {
                // 원인을 다음 요청에 알려 고치게 한다
                problems = List.of("JSON 형식 오류: 응답을 케이스로 읽을 수 없음 (" + shortReason(e) + ")");
                previous = null;
                log.write(GenerationLog.attemptLine(i, maxAttempts, System.currentTimeMillis() - t0, content.length(), problems));
                continue;
            }
            problems = new ArrayList<>(validator.check(c));
            problems.addAll(diversityProblems(c));
            problems.addAll(validator.checkDiagnosis(c, diagnoses));
            problems.addAll(CaseValidator.repetitionProblems(c, recent));
            if (problems.isEmpty()) problems.addAll(modelScoreProblems(c)); // 형식이 맞을 때만 채점해 본다
            log.write(GenerationLog.attemptLine(i, maxAttempts, System.currentTimeMillis() - t0, content.length(), problems));
            if (problems.isEmpty()) {
                remember(c);
                log.write("생성 끝 | 통과 | 시도 " + i + " | 총 " + seconds(start) + "초");
                return new Result(withId(c, newCaseId()), true, "AI가 새 케이스를 만들었습니다.", List.of(),
                        plannedSituation == null ? null : plannedSituation.id());
            }
            previous = previousJson(c);
        }
        log.write("생성 끝 | 실패(기본 케이스) | 시도 " + maxAttempts + " | 총 " + seconds(start) + "초");
        return fallback("케이스 생성에 " + maxAttempts + "번 실패해 기본 케이스로 실습합니다.", problems);
    }

    /**
     * 다시 요청할 때 보내는 직전 케이스 (한 줄 JSON). 프로그램이 정하거나 만드는 칸(id·출처·브리핑·모범 문장)은 빼서
     * 요청과 응답을 짧게 한다 (D41). 메모는 시각순으로 되돌려 보낸다(섞기는 프로그램이 다시 한다).
     */
    static String previousJson(PatientCase c) {
        com.google.gson.JsonObject o = DomainJson.gson().toJsonTree(c).getAsJsonObject();
        for (String k : List.of("id", "source", "reviewStatus", "briefing", "regimenHistory", "lithiumLevel", "safetyRounds", "sbarReference", "riskTier")) {
            o.remove(k);
        }
        if (o.get("modelAnswer") instanceof com.google.gson.JsonObject m) {
            for (String k : List.of("observation", "medication", "sbar")) m.remove(k);
        }
        if (c.rawNotes() != null && c.rawNotes().stream().allMatch(n -> n != null && n.time() != null)) {
            List<app.domain.RawNote> sorted = new ArrayList<>(c.rawNotes());
            sorted.sort(java.util.Comparator.comparing(app.domain.RawNote::time));
            o.add("rawNotes", DomainJson.gson().toJsonTree(sorted));
        }
        return new com.google.gson.Gson().toJson(o);
    }

    private static String seconds(long start) {
        return String.format("%.1f", (System.currentTimeMillis() - start) / 1000.0);
    }

    /** 다음 생성의 진단을 정한다 (점검 도구용: 질환마다 1명씩 만들 때). null이면 무작위 */
    private String forcedDiagnosis;

    CaseGenerator forDiagnosis(String name) {
        this.forcedDiagnosis = name;
        return this;
    }

    /** 진단 목록을 바꾼다 (테스트용). */
    CaseGenerator withDiagnoses(Diagnoses d) {
        this.diagnoses = d;
        return this;
    }

    /** 옛 이름·다른 표기의 진단(예: 정신분열병)을 지금 이름(조현병)으로 바꾼다 (D43, 화면과 케이스에는 지금 이름만) */
    PatientCase withCurrentDiagnosis(PatientCase c) {
        if (c == null || c.patient() == null || c.patient().diagnosis() == null) return c;
        String now = diagnoses.currentName(c.patient().diagnosis().trim());
        if (now.equals(c.patient().diagnosis())) return c;
        var p = c.patient();
        var fixed = new app.domain.Patient(p.name(), p.age(), p.sex(), p.patientNo(), p.room(), now, p.admissionType(),
                p.admissionDate(), p.hospitalDay());
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), fixed, c.adr(),
                c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(),
                c.briefing(), c.sbarReference(), c.answerKey(), c.modelAnswer(), c.rawNotes(), c.task());
    }

    /** 생성 기록을 남길 곳을 정한다 (기본은 남기지 않음). */
    public CaseGenerator withLog(GenerationLog log) {
        this.log = log == null ? GenerationLog.NONE : log;
        return this;
    }

    /** 기록에 남길 이번 요청 조건 요약 (진단·상황 유형, 지시문 원문은 남기지 않음) */
    String plannedSummary() {
        return "진단 " + plannedDiagnosis + " | 상황 " + (plannedSituation == null ? "-" : plannedSituation.id())
                + " | 근무 " + plannedShift;
    }

    /** 응답 문자열(코드 펜스 허용)을 케이스로 바꾼다. 출처는 항상 AI_GENERATED로 고정한다. */
    PatientCase parse(String content) {
        // 앞뒤 설명문·코드 펜스를 걷어 내고, 문자열 칸에 온 객체 등 흔한 형태 차이를 맞춘 뒤 읽는다
        PatientCase c = DomainJson.gson().fromJson(GeneratedCaseJson.normalize(content), PatientCase.class);
        if (c == null) throw new IllegalArgumentException("빈 응답");
        // 정답 키는 PC-01과 같은 규칙으로 채점하기 위해 쓴다(검사기가 처방과 맞는지 확인). 모범 기록은 제출 후 참고용.
        // 출처·검토 상태는 프로그램이 정한다. 메모 순서 섞기와 모범 문장·브리핑 만들기는 프로그램이 한다 (D41)
        app.domain.ModelAnswer model = withModelText(tidyModel(c.modelAnswer()));
        String briefing = blank(c.briefing()) ? briefingFrom(model) : c.briefing();
        return new PatientCase("GEN-검사중", c.title(), c.difficulty(), c.objectives(), "AI_GENERATED",
                CaseSource.AI_GENERATED, tidyDates(c.patient(), c.task()), c.adr(), c.riskTier(), tidyOrders(c.orders()), c.regimenHistory(),
                c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(), briefing,
                c.sbarReference(), tidyKey(c.answerKey()), model, shuffleNotes(tidyKinds(tidyCues(c.rawNotes())), random), c.task());
    }

    /**
     * 정답 키 동의어의 어미 맞추기 (D41, 형식 정리): 동의어가 관련 메모에 없지만 끝 한 글자(한글 어미)를 뗀 형태는 메모에 있으면
     * 뗀 형태로 바꾼다(예: '차분해진' → '차분해', 메모 '차분해짐'). 뗀 형태는 원래 낱말의 앞부분이므로 모범 기록과도 그대로 맞는다.
     * 낱말이 메모에 아예 없거나(내용 차이) 숫자·시각이 다르면 고치지 않고 검사기가 거부한다. '발언 인용'은 따옴표 안 환자 말에서 찾는다.
     */
    static PatientCase tidyKeyEndings(PatientCase c) {
        if (c == null || c.answerKey() == null || c.rawNotes() == null) return c;
        StringBuilder rel = new StringBuilder();
        for (app.domain.RawNote n : c.rawNotes()) {
            if (n != null && !n.irrelevant() && n.text() != null) rel.append(n.text()).append('\n');
        }
        String notes = keyNorm(rel.toString());
        String quoted = keyNorm(CaseValidator.quoted(rel.toString()));
        var k = c.answerKey();
        var sb = k.sbarElements();
        var sb2 = sb == null ? null : new app.domain.SbarElements(endings(sb.situation(), notes, quoted),
                endings(sb.background(), notes, quoted), endings(sb.assessment(), notes, quoted), endings(sb.recommendation(), notes, quoted));
        var k2 = new app.domain.AnswerKey(endings(k.observationElements(), notes, quoted), k.medicationElements(), sb2);
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), c.patient(), c.adr(),
                c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(),
                c.briefing(), c.sbarReference(), k2, c.modelAnswer(), c.rawNotes(), c.task());
    }

    private static final java.util.regex.Pattern HHMM = java.util.regex.Pattern.compile("([01]\\d|2[0-3]):[0-5]\\d");

    /**
     * 정답 키 SBAR 요소 보정 (D43 보완, 형식 정리). 새 사실을 만들지 않고 메모에 이미 있는 시각·낱말만 쓴다.
     * 1) 관찰 중심 틀인데 A 요소에 숫자(시각·횟수)가 하나도 없으면, 투약 뒤 재확인(REASSESS) 메모의 시각으로 '재관찰 시각=HH:mm' 요소를 더하고,
     *    모범 SBAR A에 그 시각이 없으면 'HH:mm 재확인'을 덧붙인다 (AI가 '수치를 지어내지 말라'는 지시를 따르느라 숫자 요소를 비우는 경우).
     * 2) R 요소가 메모에 없을 때, 그 요소의 시각이 메모에 있으면 '그 시각&메모와 모범 R 행에 함께 있는 낱말'로 줄인다
     *    (예: '01:00 상태 확인'이 메모에 '01:00 라운딩 때 상태 살핌'으로 있으면 '01:00&상태').
     */
    static PatientCase repairSbarKey(PatientCase c) {
        if (c == null || c.answerKey() == null || c.answerKey().sbarElements() == null || c.rawNotes() == null) return c;
        var m = c.modelAnswer();
        var report = m == null ? null : m.sbarReport();
        if (report == null) return c;
        StringBuilder rel = new StringBuilder();
        for (app.domain.RawNote n : c.rawNotes()) {
            // 검사기와 같이 메모 시각도 메모 글로 본다
            if (n != null && !n.irrelevant() && n.text() != null) rel.append(nz(n.time())).append(' ').append(n.text()).append('\n');
        }
        String notes = keyNorm(rel.toString());
        var sb = c.answerKey().sbarElements();
        List<String> assessment = new ArrayList<>(sb.assessment());
        String modelA = nz(report.assessment());
        if (CaseValidator.observationFrame(c) && assessment.stream().noneMatch(e -> e != null && e.substring(e.indexOf('=') + 1).matches("(?s).*\\d.*"))) {
            String t = c.rawNotes().stream().filter(n -> n != null && app.domain.RawNote.REASSESS.equals(n.kind()) && n.time() != null
                    && HHMM.matcher(n.time()).matches()).map(app.domain.RawNote::time).findFirst().orElse(null);
            if (t != null && notes.contains(t)) {
                assessment.add("재관찰 시각=" + t);
                if (!modelA.contains(t)) modelA = (modelA.isBlank() ? "" : modelA.strip().replaceAll("[.。]$", "") + ". ") + t + " 재확인.";
            }
        }
        StringBuilder rowsText = new StringBuilder();
        for (var x : report.recommendations()) {
            if (x != null) rowsText.append(nz(x.time())).append(' ').append(nz(x.intervention())).append('\n');
        }
        String rows = keyNorm(rowsText.toString());
        List<String> rec = new ArrayList<>();
        for (String e : sb.recommendation()) {
            // 견본 자리 표시를 '없음'으로 채운 빈 요소(예: 'HH:mm 정규 투약=없음')는 뺀다. 남은 요소 수는 검사기가 본다
            if (emptyElement(e)) continue;
            rec.add(e == null || app.scoring.ElementPattern.parse(e).foundIn(rel.toString()) ? e : shortenRecommendation(e, notes, rows));
        }
        // 3) 다음 근무 시간 안에 정규 투약이 있는데 R에 그 요소가 없으면, 처방의 그 시각과 메모에 쓴 약 이름으로 요소를 더한다
        //    (메모에 그 시각과 약 이름이 있을 때만. 모범 R 행에 그 시각 행이 없으면 '약 이름 투약 확인' 행을 더한다)
        List<app.domain.SbarRecommendation> rowsList = new ArrayList<>(report.recommendations());
        app.domain.Shift sh = CaseValidator.taskShift(c.task());
        if (sh != null) {
            AllowedDrugs allowed = AllowedDrugs.load();
            List<String> allNames = new ArrayList<>();
            List<app.domain.Medication> nextOrders = new ArrayList<>();
            for (app.domain.Medication o : c.orders()) {
                if (o == null || o.type() != app.domain.OrderType.REGULAR || o.drugName() == null) continue;
                allNames.addAll(drugNamesOf(o.drugName(), allowed));
                if (o.scheduleTimes().stream().anyMatch(t -> t != null && HHMM.matcher(t).matches() && CaseValidator.inNextShift(sh, t))) nextOrders.add(o);
            }
            boolean hasMed = rec.stream().anyMatch(e -> e != null && HHMM.matcher(e.substring(e.indexOf('=') + 1)).find()
                    && allNames.stream().anyMatch(n -> keyNorm(e.substring(e.indexOf('=') + 1)).contains(keyNorm(n))));
            outer:
            for (app.domain.Medication o : hasMed ? List.<app.domain.Medication>of() : nextOrders) {
                List<String> names = drugNamesOf(o.drugName(), allowed).stream().filter(n -> notes.contains(keyNorm(n))).toList();
                if (names.isEmpty()) continue;
                for (String t : o.scheduleTimes()) {
                    if (t == null || !HHMM.matcher(t).matches() || !CaseValidator.inNextShift(sh, t) || !notes.contains(t)) continue;
                    rec.add(0, t + " 정규 투약=" + t + "&" + String.join("|", names));
                    boolean rowHas = rowsList.stream().anyMatch(x -> x != null && t.equals(x.time())
                            && names.stream().anyMatch(n -> keyNorm(nz(x.intervention())).contains(keyNorm(n))));
                    if (!rowHas) rowsList.add(new app.domain.SbarRecommendation(t, names.get(0) + " 투약 확인"));
                    break outer;
                }
            }
        }
        var sb2 = new app.domain.SbarElements(sb.situation(), sb.background(), assessment, rec);
        var k2 = new app.domain.AnswerKey(c.answerKey().observationElements(), c.answerKey().medicationElements(), sb2);
        // 4) 모범 SBAR 글에 옮겨 적힌 정답 키 기호(| &)는 문장 표기로 바꾼다 (형식 정리)
        List<app.domain.SbarRecommendation> plainRows = new ArrayList<>();
        for (var x : rowsList) plainRows.add(x == null ? null : new app.domain.SbarRecommendation(x.time(), plainKeySymbols(x.intervention())));
        var report2 = new app.domain.SbarReport(plainKeySymbols(report.situation()), plainKeySymbols(report.background()),
                plainKeySymbols(modelA), plainRows);
        // 모범 SBAR 문장은 구조화된 SBAR에서 다시 만든다
        var m2 = withModelText(new app.domain.ModelAnswer(m.observation(), m.medication(), null, m.observationRecord(), m.medicationRecord(), report2));
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), c.patient(), c.adr(),
                c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(),
                c.briefing(), c.sbarReference(), k2, m2, c.rawNotes(), c.task());
    }

    /** 처방 약명과 허용 약물 목록의 이름·별칭 (괄호 안 한글 이름 포함) */
    static List<String> drugNamesOf(String drugName, AllowedDrugs allowed) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        allowed.find(drugName).ifPresent(d -> { out.addAll(d.aliases()); out.add(d.name()); });
        var paren = java.util.regex.Pattern.compile("\\(([^)]+)\\)").matcher(drugName);
        while (paren.find()) out.add(paren.group(1).strip());
        out.add(drugName.replaceAll("\\(.*\\)", "").strip());
        out.removeIf(x -> x.length() < 2);
        return new ArrayList<>(out);
    }

    /** 모범 글의 정답 키 기호: '&'는 띄어쓰기, '|'는 '/'로 */
    static String plainKeySymbols(String s) {
        return s == null ? null : s.replace("&", " ").replace("|", "/").replaceAll(" {2,}", " ");
    }

    /** 동의어가 '없음'·'해당 없음'·'-' 같은 빈 표시뿐인 요소 (견본 자리 표시를 채우지 못한 것) */
    static boolean emptyElement(String e) {
        if (e == null) return false;
        int eq = e.indexOf('=');
        if (eq < 0) return false;
        for (String g : e.substring(eq + 1).split("[|&]")) {
            String x = g.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
            if (!(x.isEmpty() || x.equals("없음") || x.equals("해당없음") || x.equals("-") || x.equals("n/a") || x.equals("hh:mm"))) return false;
        }
        return true;
    }

    /** R 요소 하나를 '메모와 모범 R 행에 모두 있는 시각&낱말'로 줄인다. 그런 시각이나 낱말이 없으면 그대로 둔다 (검사기가 거부) */
    static String shortenRecommendation(String e, String notes, String rows) {
        int eq = e.indexOf('=');
        if (eq <= 0) return e;
        String syn = e.substring(eq + 1);
        var mt = HHMM.matcher(syn);
        String time = null;
        while (mt.find()) {
            if (notes.contains(mt.group()) && rows.contains(mt.group())) { time = mt.group(); break; }
        }
        if (time == null) return e;
        java.util.LinkedHashSet<String> words = new java.util.LinkedHashSet<>();
        for (String w : syn.split("[|&\\s]+")) {
            String x = w.strip();
            if (x.length() < 2 || HHMM.matcher(x).find() || COMMON_WORDS.contains(x)) continue;
            String k = keyNorm(x);
            if (notes.contains(k) && rows.contains(k)) words.add(x);
        }
        if (words.isEmpty()) return e;
        return e.substring(0, eq) + "=" + time + "&" + String.join("|", words);
    }

    private static List<String> endings(List<String> elements, String notes, String quoted) {
        if (elements == null) return null;
        List<String> out = new ArrayList<>();
        for (String e : elements) {
            int eq = e == null ? -1 : e.indexOf('=');
            if (eq <= 0) {
                out.add(e);
                continue;
            }
            String label = e.substring(0, eq);
            String where = label.trim().equals("발언 인용") ? quoted : notes;
            List<String> groups = new ArrayList<>();
            for (String g : e.substring(eq + 1).split("&", -1)) {
                List<String> alts = new ArrayList<>();
                for (String a : g.split("\\|", -1)) alts.add(ending(a, where));
                groups.add(String.join("|", alts));
            }
            out.add(label + "=" + String.join("&", groups));
        }
        return out;
    }

    /** 동의어 하나: 메모에 있으면 그대로, 없고 끝 한글 한 글자를 뗀 형태(2글자 이상)가 있으면 뗀 형태 */
    static String ending(String alt, String where) {
        String a = alt.trim();
        if (a.isEmpty() || where.contains(keyNorm(a))) return alt;
        // 시각 앞의 '다음날·다음 날·익일'은 R 행 시각 표기라 메모에 없으면 뗀다 (예: '다음날 08:30' → '08:30')
        String noDay = a.replaceAll("(다음\\s*날|익일)\\s*(?=\\d{1,2}:\\d{2})", "").trim();
        if (!noDay.equals(a) && !noDay.isEmpty() && where.contains(keyNorm(noDay))) return noDay;
        char last = a.charAt(a.length() - 1);
        if (last < '\uAC00' || last > '\uD7A3') return alt;
        String cut = a.substring(0, a.length() - 1).trim();
        if (keyNorm(cut).length() < 2 || !where.contains(keyNorm(cut))) return alt;
        return cut;
    }

    private static String keyNorm(String s) {
        return app.scoring.ElementPattern.trimZeroDecimal(s.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    /**
     * 모범 문장(observation·medication·sbar)이 비어 있으면 구조화된 모범 기록으로 만든다 (D41: 응답을 줄이려고 AI에게 쓰지 않게 함).
     * 구조화된 기록의 글을 그대로 이어 붙일 뿐 새 내용을 넣지 않는다.
     */
    static app.domain.ModelAnswer withModelText(app.domain.ModelAnswer m) {
        if (m == null) return null;
        String obs = m.observation(), med = m.medication(), sbar = m.sbar();
        var o = m.observationRecord();
        if (blank(obs) && o != null) {
            obs = nz(o.narrative());
            if (!blank(o.intervention()) && !obs.contains(o.intervention().trim())) obs = (obs + " " + o.intervention().trim()).trim();
        }
        var r = m.medicationRecord();
        if (blank(med) && r != null) {
            StringBuilder sb = new StringBuilder();
            sb.append(nz(r.administeredTime())).append(' ').append(nz(r.drugName())).append(' ').append(nz(r.dose()))
                    .append(nz(r.unit())).append(' ').append(nz(r.route())).append(" 투여");
            if (!blank(r.reason())) sb.append("(").append(r.reason().trim()).append(")");
            sb.append('.');
            if (Boolean.TRUE.equals(r.oralCheck())) sb.append(" 구강 확인.");
            if (!blank(r.reassessmentPlan())) sb.append(' ').append(r.reassessmentPlan().trim()).append('.');
            med = sb.toString().replaceAll("\\s+", " ").replace("..", ".").trim();
        }
        var b = m.sbarReport();
        if (blank(sbar) && b != null) {
            StringBuilder sb = new StringBuilder();
            sb.append("S: ").append(nz(b.situation())).append("\nB: ").append(nz(b.background()))
                    .append("\nA: ").append(nz(b.assessment())).append("\nR: ");
            List<String> rows = new ArrayList<>();
            for (var x : b.recommendations()) {
                if (x == null) continue;
                rows.add((nz(x.time()) + " " + app.domain.SbarRecommendation.withoutLeadingTime(x.time(), nz(x.intervention()))).trim());
            }
            sbar = sb.append(String.join(", ", rows)).toString();
        }
        return new app.domain.ModelAnswer(obs, med, sbar, o, r, b);
    }

    /** 브리핑(학생에게 보이지 않는 정리된 사실, 해설용)이 없으면 모범 관찰 서술과 PRN 투약 시각으로 만든다. */
    static String briefingFrom(app.domain.ModelAnswer m) {
        if (m == null || m.observationRecord() == null || blank(m.observationRecord().narrative())) return null;
        String text = m.observationRecord().narrative().trim();
        var r = m.medicationRecord();
        if (r != null && !blank(r.administeredTime()) && !text.contains(r.administeredTime())) {
            text += " 투약 " + r.administeredTime() + ".";
        }
        return text;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * 프로그램이 정한 근무 날짜와 입원 일수를 결과에 덮어쓴다 (D38). task의 첫 날짜를 근무 날짜로 바꾸고(없으면 앞에 붙임),
     * patient.hospitalDay를 정한 값으로, 입원일 = 근무 날짜 − (입원 일수 − 1)로 맞춘다. 메모의 '입원 N일째'는 검사기가 본다.
     */
    PatientCase withPlannedDates(PatientCase c) {
        if (plannedShiftDate == null || plannedHospitalDay == null || c.patient() == null) return c;
        String date = plannedShiftDate.toString();
        String task = c.task() == null ? date : c.task();
        var m = java.util.regex.Pattern.compile("\\d{4}-\\d{2}-\\d{2}").matcher(task);
        task = m.find() ? task.substring(0, m.start()) + date + task.substring(m.end()) : date + " " + task;
        app.domain.Patient p = c.patient();
        app.domain.Patient fixed = tidyDates(new app.domain.Patient(p.name(), p.age(), p.sex(), p.patientNo(), p.room(),
                p.diagnosis(), p.admissionType(), p.admissionDate(), plannedHospitalDay), task);
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), fixed, c.adr(),
                c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(),
                c.briefing(), c.sbarReference(), c.answerKey(), c.modelAnswer(), c.rawNotes(), task);
    }

    /** 이번 요청의 근무 날짜 (테스트·확인용) */
    java.time.LocalDate plannedShiftDate() { return plannedShiftDate; }

    /** 이번 요청의 입원 일수 (테스트·확인용) */
    Integer plannedHospitalDay() { return plannedHospitalDay; }

    /** 과제 안내(task)의 근무 날짜 (첫 yyyy-MM-dd). 없으면 null. */
    public static java.time.LocalDate taskDate(String task) {
        if (task == null) return null;
        var m = java.util.regex.Pattern.compile("(\\d{4}-\\d{2}-\\d{2})").matcher(task);
        if (!m.find()) return null;
        try {
            return java.time.LocalDate.parse(m.group(1));
        } catch (java.time.format.DateTimeParseException e) {
            return null;
        }
    }

    /**
     * 입원일을 근무 날짜와 입원 일수로 다시 계산한다: 입원일 = 근무 날짜 − (입원 일수 − 1) (입원한 날이 1일째).
     * AI가 날짜를 서로 맞지 않게 쓰는 일이 있어 프로그램이 맞춘다. 근무 날짜나 입원 일수가 없으면 그대로 두어 검사기가 알린다.
     */
    static app.domain.Patient tidyDates(app.domain.Patient p, String task) {
        java.time.LocalDate shift = taskDate(task);
        if (p == null || shift == null || p.hospitalDay() == null || p.hospitalDay() < 1) return p;
        String admission = shift.minusDays(p.hospitalDay() - 1L).toString();
        return new app.domain.Patient(p.name(), p.age(), p.sex(), p.patientNo(), p.room(), p.diagnosis(),
                p.admissionType(), admission, p.hospitalDay());
    }

    /** 메모 종류 표기를 코드로 맞추고, 관련 없는 메모에 종류가 없으면 IRRELEVANT를 붙인다. */
    static List<app.domain.RawNote> tidyKinds(List<app.domain.RawNote> notes) {
        if (notes == null) return null;
        List<app.domain.RawNote> out = new ArrayList<>();
        for (app.domain.RawNote n : notes) {
            if (n == null) {
                out.add(null);
                continue;
            }
            String k = app.domain.RawNote.normalizeKind(n.kind());
            if (k == null && n.irrelevant()) k = app.domain.RawNote.IRRELEVANT;
            out.add(n.withKind(k));
        }
        return out;
    }

    // ---- 용량 표기 정리: AI가 "1.0"으로 준 값을 "1"로 저장해 화면·정답 키·모범 기록을 같은 표기로 맞춘다 ----

    private static String tidy(String s) {
        return app.scoring.ElementPattern.trimZeroDecimal(s);
    }

    private static List<String> tidyAll(List<String> list) {
        return list == null ? null : list.stream().map(CaseGenerator::tidy).toList();
    }

    /** 처방의 용량 "1.0" → "1". */
    static List<app.domain.Medication> tidyOrders(List<app.domain.Medication> orders) {
        if (orders == null) return null;
        return orders.stream().map(m -> new app.domain.Medication(m.orderId(), m.type(), m.drugName(), tidy(m.dose()),
                m.unit(), m.route(), m.frequency(), m.scheduleTimes(), m.prnIndication(), m.note())).toList();
    }

    /** 정답 키 요소의 숫자 표기 정리 (예: "투약=…&1.0mg|1.0 mg&…" → "1mg|1 mg"). 시각(09:30)은 바뀌지 않는다. */
    static app.domain.AnswerKey tidyKey(app.domain.AnswerKey k) {
        if (k == null) return null;
        app.domain.SbarElements s = k.sbarElements();
        app.domain.SbarElements s2 = s == null ? null : new app.domain.SbarElements(tidyAll(s.situation()),
                tidyAll(s.background()), tidyAll(s.assessment()), tidyAll(s.recommendation()));
        return new app.domain.AnswerKey(tidyAll(k.observationElements()), tidyAll(k.medicationElements()), s2);
    }

    /** 모범 투약 기록의 용량 "1.0" → "1". */
    static app.domain.ModelAnswer tidyModel(app.domain.ModelAnswer m) {
        if (m == null || m.medicationRecord() == null) return m;
        app.domain.MedicationRecord r = m.medicationRecord();
        app.domain.MedicationRecord r2 = new app.domain.MedicationRecord(r.orderId(), r.drugName(), tidy(r.dose()), r.unit(),
                r.route(), r.administeredTime(), r.result(), r.reason(), r.orderBasis(), r.oralCheck(), r.reassessmentPlan());
        return new app.domain.ModelAnswer(m.observation(), m.medication(), m.sbar(), m.observationRecord(), r2, m.sbarReport());
    }

    /**
     * 관련 없는 메모의 알아볼 낱말(cues) 정리: 그 메모 글에 없거나 관련 있는 메모에도 나오는 흔한 낱말(예: '측정', '침상')은 뺀다.
     * 메모 내용은 바꾸지 않는다. 남는 낱말이 없으면 그 메모 글에서 관련 메모에 없는 낱말을 골라 쓰고(cuesFromText),
     * 그런 낱말도 없으면 그대로 두어 검사기가 이유를 알리게 한다.
     */
    static List<app.domain.RawNote> tidyCues(List<app.domain.RawNote> notes) {
        if (notes == null) return null;
        String relevant = notes.stream().filter(n -> n != null && !n.irrelevant() && n.text() != null)
                .map(n -> squash(n.text())).reduce("", (a, b) -> a + "\n" + b);
        List<app.domain.RawNote> out = new ArrayList<>();
        for (app.domain.RawNote n : notes) {
            if (n == null || !n.irrelevant()) {
                out.add(n);
                continue;
            }
            String own = squash(n.text());
            List<String> keep = n.cues().stream().filter(c -> c != null && !c.isBlank())
                    .filter(c -> own.contains(squash(c)) && !relevant.contains(squash(c))).toList();
            if (keep.isEmpty()) keep = cuesFromText(n.text(), relevant);
            out.add(keep.isEmpty() ? n : new app.domain.RawNote(n.time(), n.text(), true, keep, n.kind()));
        }
        return out;
    }

    /** 알아볼 낱말로 쓰지 않는 흔한 말 */
    private static final java.util.Set<String> COMMON_WORDS = java.util.Set.of("측정", "침상", "지원", "확인", "환자", "요청",
            "문의", "전화", "완료", "다른", "관련", "시간", "병동", "간호사", "옴", "함", "받음", "드림", "해줌", "있음", "없음");
    /** 낱말 끝에서 떼는 조사·메모체 끝말 (긴 것부터) */
    private static final List<String> PARTICLES = List.of("에서", "으로", "에게", "이", "가", "을", "를", "은", "는", "에", "로",
            "와", "과", "의", "도", "함", "옴", "됨");

    /**
     * 관련 없는 메모의 알아볼 낱말이 모두 빠졌을 때, 그 메모 글에서 관련 있는 메모에 나오지 않는 낱말(2글자 이상, 조사 뗌)을
     * 최대 3개 고른다. 메모 글에 있는 낱말만 쓰므로 새 내용을 지어내지 않는다.
     */
    static List<String> cuesFromText(String text, String relevantSquashed) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        for (String w : text.split("[^\\p{L}\\p{N}]+")) {
            for (String p : PARTICLES) {
                if (w.length() > p.length() + 1 && w.endsWith(p)) {
                    w = w.substring(0, w.length() - p.length());
                    break;
                }
            }
            if (w.length() < 2 || w.matches(".*\\d.*") || COMMON_WORDS.contains(w)) continue;
            if (relevantSquashed.contains(squash(w)) || out.contains(w)) continue;
            out.add(w);
            if (out.size() == 3) break;
        }
        return out;
    }

    /**
     * 메모 순서 섞기 (D41): AI는 메모를 시각순으로 쓰고, 프로그램이 첫 메모(근무 시작 인계)는 두고 나머지 순서를 무작위로 섞는다.
     * 시각이 거꾸로 된 곳이 2곳 이상 되게 한다(두서없는 메모). 메모 글·시각은 바꾸지 않고 보이는 순서만 바꾼다.
     * 시각이 비었거나 형식이 다르면 그대로 두어 검사기가 알린다.
     */
    static List<app.domain.RawNote> shuffleNotes(List<app.domain.RawNote> notes, java.util.Random random) {
        if (notes == null || notes.size() < 4) return tidyOrder(notes);
        for (app.domain.RawNote n : notes) {
            if (n == null || n.time() == null || !n.time().matches("\\d{2}:\\d{2}")) return notes;
        }
        List<app.domain.RawNote> sorted = new ArrayList<>(notes);
        sorted.sort(java.util.Comparator.comparing(app.domain.RawNote::time)); // 같은 시각은 원래 순서
        for (int tries = 0; tries < 50; tries++) {
            List<app.domain.RawNote> rest = new ArrayList<>(sorted.subList(1, sorted.size()));
            java.util.Collections.shuffle(rest, random);
            List<app.domain.RawNote> out = new ArrayList<>();
            out.add(sorted.get(0));
            out.addAll(rest);
            if (descents(out) >= 2) return out;
        }
        return tidyOrder(notes);
    }

    /** 앞 메모보다 시각이 이른 메모 수 */
    static int descents(List<app.domain.RawNote> notes) {
        int d = 0;
        for (int i = 1; i < notes.size(); i++) {
            if (notes.get(i).time().compareTo(notes.get(i - 1).time()) < 0) d++;
        }
        return d;
    }

    /**
     * 메모 순서 정리: 메모가 시각순으로 완전히 정렬돼 있으면 가운데의 시각이 다른 이웃 두 메모의 자리를 바꿔
     * 순서를 일부 섞는다(두서없는 메모). 메모 글·시각은 바꾸지 않고 보이는 순서만 바꾼다.
     */
    static List<app.domain.RawNote> tidyOrder(List<app.domain.RawNote> notes) {
        if (notes == null || notes.size() < 3) return notes;
        for (int i = 1; i < notes.size(); i++) {
            app.domain.RawNote a = notes.get(i - 1);
            app.domain.RawNote b = notes.get(i);
            if (a == null || b == null || a.time() == null || b.time() == null) return notes;
            if (b.time().compareTo(a.time()) < 0) return notes; // 이미 섞여 있음
        }
        List<app.domain.RawNote> out = new ArrayList<>(notes);
        int mid = out.size() / 2;
        for (int d = 0; d < out.size(); d++) {
            for (int i : new int[] {mid + d, mid - d}) {
                if (i >= 1 && i < out.size() && !out.get(i).time().equals(out.get(i - 1).time())) {
                    java.util.Collections.swap(out, i - 1, i);
                    return out;
                }
            }
        }
        return notes; // 모든 시각이 같으면 그대로 (검사기가 알린다)
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(java.util.Locale.ROOT);
    }

    /** 케이스 ID만 바꾼 사본. */
    private static PatientCase withId(PatientCase c, String id) {
        return new PatientCase(id, c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), c.patient(),
                c.adr(), c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(),
                c.safetyRounds(), c.briefing(), c.sbarReference(), c.answerKey(), c.modelAnswer(), c.rawNotes(), c.task());
    }

    /**
     * 모범 기록을 자기 케이스 정답 키로 채점해 100점인지 확인한다 (생성 직후 검사).
     * 모범 기록이 만점이 아니면 정답 키와 모범 기록이 어긋난 것이므로 거부하고 다시 생성한다.
     */
    static List<String> modelScoreProblems(PatientCase c) {
        var m = c.modelAnswer();
        if (m == null || m.observationRecord() == null || m.medicationRecord() == null || m.sbarReport() == null) {
            return List.of("modelAnswer의 observationRecord·medicationRecord·sbarReport(구조화된 모범 기록)가 필요함");
        }
        app.scoring.Scorer.Result r = app.scoring.Scorer.evaluate(c, List.of(m.observationRecord()),
                List.of(m.medicationRecord()), m.sbarReport());
        if (r.score() != null && r.score() >= 100.0 - 1e-9) return List.of();
        List<String> out = new ArrayList<>();
        out.add("모범 기록이 자기 정답 키로 " + (r.score() == null ? "미산출" : r.score() + "점") + " (100점이어야 함)");
        r.checks().stream()
                .filter(x -> x.status() == app.domain.CheckStatus.MISSING || x.status() == app.domain.CheckStatus.MISMATCH)
                .limit(6)
                .forEach(x -> out.add("모범 기록 " + x.ruleId() + " " + x.targetRef() + ": " + x.message()));
        // 관찰 핵심 사실이 빠졌으면 어떤 동의어를 넣어야 하는지 구체적으로 알린다 (같은 실수를 되풀이하지 않게)
        if (c.answerKey() != null) {
            for (var e : app.scoring.ElementPattern.parseAll(c.answerKey().observationElements())) {
                boolean missing = r.checks().stream().anyMatch(x -> x.status() == app.domain.CheckStatus.MISSING
                        && x.targetRef().equals("observation.fact[" + e.label() + "]"));
                if (missing) {
                    String raw = c.answerKey().observationElements().stream()
                            .filter(x -> x != null && x.startsWith(e.label() + "=")).findFirst().orElse(e.label());
                    out.add("고치는 법: modelAnswer.observationRecord의 narrative나 intervention에 정답 키 '" + raw
                            + "'의 동의어 하나를 글자 그대로 넣는다 (동의어는 메모에 있는 낱말이어야 함)");
                }
            }
        }
        // SBAR 요소가 빠졌으면: 모범 SBAR 칸에 정답 키 동의어를 글자 그대로 쓰거나, 동의어에 모범 문장의 표기를 더한다
        if (r.checks().stream().anyMatch(x -> "R9".equals(x.ruleId()) && x.status() == app.domain.CheckStatus.MISSING)) {
            out.add("고치는 법: modelAnswer.sbarReport의 해당 칸에 sbarElements 동의어 하나를 글자 그대로 쓴다. "
                    + "수치는 표기가 달라지기 쉬우므로(예: 'VAS 8→2'와 'VAS 8에서 2로') 정답 키 동의어에 메모·모범 문장에 쓴 표기를 모두 넣는다(예: 재평가 수치=8에서 2로|8→2|2로)");
        }
        return out;
    }

    private static String shortReason(RuntimeException e) {
        Throwable t = e;
        while (t.getCause() != null) t = t.getCause();
        String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
        int cut = m.indexOf("\nSee ");
        if (cut > 0) m = m.substring(0, cut);
        return m.length() > 160 ? m.substring(0, 160) : m;
    }

    private Result fallback(String message, List<String> problems) {
        String id = loader.exists(FIXED_ID) ? FIXED_ID : DEMO_ID;
        return new Result(loader.load(id), false, message, new ArrayList<>(problems));
    }

    /** 생성한 케이스를 JSON 파일로 내보낸다. 사람이 검토한 뒤 PC-01.json으로 저장할 때 쓴다 (D24). */
    public static void export(PatientCase c, Path file) throws IOException {
        Files.writeString(file, DomainJson.toJson(c), StandardCharsets.UTF_8);
    }

    /** 저장된 실습 기록에서 케이스를 다시 읽는다. 생성 케이스 원문이 없으면 null (같은 환자 재현, S9). */
    public static PatientCase restore(Attempt a) {
        if (a == null || a.generatedCaseJson() == null || a.generatedCaseJson().isBlank()) return null;
        return app.ai.AiText.cleanCase(DomainJson.fromJson(a.generatedCaseJson(), PatientCase.class));
    }

    String systemPrompt() {
        return "너는 간호학생 정신과 실습용 가상 환자 케이스를 만든다. 실제 환자 정보를 쓰지 않는다. "
                + "반드시 아래 견본과 같은 키와 값 형식의 JSON 객체 하나만 답한다(설명문 없이). "
                + "JSON은 들여쓰기·줄바꿈 없이 한 줄로 쓴다(응답 시간을 줄이기 위해). "
                + app.ai.AiClient.PLAIN_TEXT
                + "견본에 없는 키(briefing, modelAnswer의 observation·medication·sbar 문장)는 쓰지 않는다(프로그램이 구조화된 모범 기록으로 만든다). "
                + "title은 문자열이다. type은 REGULAR|PRN|PAST, shift는 DAY|EVENING|NIGHT, 시각은 HH:mm. "
                + "약물·용량은 허용 목록 안에서만 고르고, 정규 처방은 (1회 용량 × scheduleTimes 수)가 1일 허용 범위 안이어야 한다. "
                + "answerKey.medicationElements는 PRN 처방과 같은 약명·용량·경로여야 하고, 시각은 PRN 투약 시각이다. "
                + "observationLog는 2건 이상, vitals는 2회 이상(서로 다른 시각) 넣는다. "
                + "vitals는 생리적으로 가능한 값만 쓴다(수축기 70~200, 이완기 40~130, 맥박 40~160, 호흡 8~40, 체온 34~41, SpO2 80~100). "
                + "학생이 담당 간호사 입장이다. 모범 기록에서 학생(간호사)을 제3자로 쓰지 말고(예: '간호사에게 알리고' 금지), "
                + "간호 행위는 행동 그대로 서술한다(예: 1:1로 조용한 곳에서 대화하며 안정을 도움). "
                + "modelAnswer.observationRecord.narrative에는 PRN 투약 시각, answerKey '장소' 동의어 중 하나, 큰따옴표 안 환자 발언(answerKey '발언 인용' 동의어 포함)이 반드시 들어간다. "
                + "answerKey의 약명 동의어는 한글·영어를 모두 쓰고(예: 로라제팜|Lorazepam), 경로는 반드시 PO|경구로 쓴다. "
                + "id는 쓰지 않는다(프로그램이 붙인다). "
                + "modelAnswer에는 구조화된 observationRecord·medicationRecord·sbarReport를 넣고, "
                + "이 구조화된 모범 기록이 answerKey의 모든 요소를 포함해 자기 정답 키로 100점이어야 한다"
                + "(관찰 서술에 큰따옴표로 환자 발언 인용, 판단 표현 대신 관찰한 행동, 재평가 시각 포함; 투약 기록의 모든 칸 채움; 모든 시각은 HH:mm). "
                + "answerKey 요소의 동의어는 자리 표시 없이 실제 낱말로 쓰고, 이 케이스의 사건에 맞게 정한다(견본 낱말을 그대로 베끼지 않는다). "
                + "'발언 인용' 동의어는 따옴표 없이 환자 발언 속 핵심 낱말 1~3개다(문장 전체 금지). "
                + "answerKey.observationElements의 투약 요소는 정확히 '투약=한글약명|영문약명&{용량}mg|{용량} mg&PO|경구' 형식이다(경로 묶음은 PO|경구 하나). "
                + "모범 기록(구조화된 기록의 모든 글)은 학생에게 보여 줄 자연스러운 문장이며 정답 키 기호(| &)를 쓰지 않는다. "
                + "observationRecord.narrative에는 observationElements 각 요소(장소·행동·발언 인용·간호·투약·재평가)의 동의어 중 하나를 글자 그대로 넣고, "
                + "sbarReport의 S·B·A·R 각 칸에는 sbarElements 해당 영역 요소의 동의어를 글자 그대로 넣는다. "
                + "sbarReport.recommendations의 time도 반드시 HH:mm 시각이다(예: 16:00). DAY·EVENING·NIGHT 같은 근무 이름이나 '다음 근무'를 time에 쓰지 않는다. "
                + "recommendations의 intervention 글에는 시각을 다시 쓰지 않는다(time이 18:30이면 intervention은 '탄산리튬 투약 확인 바랍니다', '18:30 탄산리튬…' 금지). "
                + "리튬(탄산리튬, Lithium carbonate)을 처방에 넣을 때는 반드시 기본 케이스와 같은 정규 300mg PO 1일 3회, "
                + "scheduleTimes [\"08:30\",\"12:30\",\"18:30\"]로 쓰고 다른 용량·횟수·시각을 쓰지 않는다. "
                + "메모·모범 기록에 리튬 용량을 쓸 때도 300mg만 쓴다. "
                + "모범 기록은 다음 채점 기준도 만족해야 한다: "
                + "재평가 계획은 '재평가' 낱말과 시각을 한 문장에 함께 쓰고(예: '10:00(투여 30분 후) 재평가 예정', "
                + "medicationRecord.reassessmentPlan '10:00 재평가'), '재평가 안 함·없음·생략' 같은 부정 표현을 쓰지 않는다. "
                + "PRN을 투여한 medicationRecord는 result GIVEN, oralCheck true, reason을 채운다. "
                + "sbarReport의 S·B·A·R 각 칸과 recommendations(시각+중재 글)에 sbarElements 해당 영역의 모든 요소 동의어가 하나씩 들어가야 한다"
                + "(R 요소가 '18:30&리튬'처럼 시각과 약을 함께 요구하면 그 시각 행의 중재에 약명을 쓴다). "
                + "sbarElements는 기본 케이스(PC-01)만큼 구체적이어야 한다: "
                + "situation 2개 이상(이번 사건, PRN 투약 약명 예: PRN 투여=prn|로라제팜|lorazepam), "
                + "background 3개 이상(진단명, 입원 일수 예: 입원 N일=N일(patient.hospitalDay와 같은 N), 현재 정규 처방 약명 예: 현재 처방=아리피프라졸|aripiprazole), "
                + "assessment 2개 이상이고 그중 하나는 재평가 수치(숫자 포함). 수치 요소의 동의어는 REASSESS 메모와 모범 SBAR에 실제로 쓴 수치 표기를 글자 그대로 쓰고, "
                + "표기가 달라도 맞도록 여러 개 쓴다(예: 메모가 'VAS 8에서 2로'면 재평가 수치=8에서 2로|8→2|2로. 견본 수치를 베끼지 않고 이 케이스의 수치를 쓴다), "
                + "recommendation은 다음 근무 시간 안의 정규 투약이 있으면 2개 이상(그 시각과 약 예: 18:30 리튬 투약=18:30&리튬|lithium, 관찰 계획 예: 다음 근무 관찰=관찰), "
                + "없으면 시각이 있는 관찰 계획 1~2개(예: 01:00 수면 관찰=01:00&수면). R 요소의 시각과 낱말은 다음 근무 전달 메모에 글자 그대로 쓴다. "
                + "이 요소들은 메모에 있어야 하고, 모범 SBAR(sbarReport)도 나이·성별, 진단, 입원 일수, 정규 처방, 알레르기, 재평가 수치, 다음 투약 시각을 담은 문장으로 쓴다"
                + "(예: B '28세 여성, 조현정동장애로 동의입원 14일차. 현재 처방 아리피프라졸 10mg PO 1일 1회, 탄산리튬 300mg PO 1일 3회. Penicillin 알레르기.').\n"
                + RAW_NOTES_RULES
                + "견본:\n" + TEMPLATE;
    }

    /**
     * 원자료 메모 조건. 학생 화면에는 rawNotes(두서없는 근무 중 메모)와 task를 보여 주고,
     * 학생은 메모에서 필요한 사실만 골라 기록한다. CaseValidator가 같은 조건을 검사한다.
     * 메모 배열은 AI가 시각순으로 쓰고 프로그램이 섞는다 (D41).
     */
    static final String RAW_NOTES_RULES = "학생 화면에는 rawNotes(원자료 메모)와 task(과제 안내)만 보인다. rawNotes 조건:\n"
            + "(a) 담당 간호사(학생)가 근무 중에 적어 둔 짧은 메모 10~12개, 각각 {\"time\":\"HH:mm\",\"text\":\"…\"}. "
            + "배열은 시각 순서대로 쓴다(학생 화면에 보일 때는 프로그램이 순서를 섞는다).\n"
            + "각 메모에 \"kind\"(종류)를 붙인다: HANDOFF(인계), EVENT(사건 관찰), SPEECH(환자 말), INTERVENTION(간호 중재), "
            + "PRN(PRN 투약), REASSESS(재평가), VITALS(활력징후), NEXT_SHIFT(다음 근무 전달), IRRELEVANT(관련 없음, irrelevant:true와 함께). "
            + "EVENT·SPEECH·INTERVENTION·PRN·REASSESS 메모는 각각 1개 이상 둔다. "
            + "각 메모에 적는 시각은 자연스러운 사건 흐름이어야 한다: "
            + "관찰(EVENT) → 말 걸기(SPEECH) → 1:1·조용한 곳 같은 간호 중재(INTERVENTION) → 중재로 가라앉지 않으면 PRN 투약(PRN) → "
            + "투약 30분 뒤 재평가(REASSESS). 즉 EVENT ≤ SPEECH ≤ INTERVENTION ≤ PRN < REASSESS이고(각 종류의 가장 이른 시각 기준), "
            + "재평가는 PRN 투약 20~60분 뒤(보통 30분), PRN 메모 시각은 answerKey 투약 시각(medicationElements 시각=…)과 같다. "
            + "간호 중재를 투약 뒤 몇 시간 늦게 쓰지 않는다.\n"
            + "(b) 환자 말은 정리하지 않은 원문 그대로 큰따옴표 안에 쓴다. 기본 케이스 수준으로 끊기고 반복되고 두서없게 쓴다: "
            + "환자 말(큰따옴표)이 들어간 관련 메모를 반드시 2~3개(한 메모에 몰지 말고 서로 다른 시각의 메모에 나눠서) 두고, 환자 말 전체에 말줄임표(…)를 3번 이상 넣고, "
            + "적어도 한 메모의 환자 말에서는 같은 낱말(2글자 이상)을 2~3번 되풀이한다. "
            + "형식(낱말은 자리 표시, 이번 상황에 맞게 새로 쓴다): \"(말 조각)… (낱말A), (낱말A)… (말 조각)… (낱말B)\". "
            + "매끄럽게 정리된 한 문장만 쓰지 않는다. 환자 말과 관찰 행동은 이번 상황 유형에 맞게 새로 정하고, 흔한 예시를 되풀이하지 않는다.\n"
            + "(c) 메모에 다음이 모두 있어야 한다: 근무 시작 인계(진단·입원 일수·현재 처방), 사건 장소와 시각, 관찰한 행동, "
            + "간호 중재(행동 그대로), PRN 투약(약명·용량·경로·투여 시각·사유·구강 확인), 재평가 시각과 결과, "
            + "다음 근무에 넘길 일(정규 투약 시각·관찰). 활력징후를 메모에 쓰면 vitals 값과 같아야 한다. "
            + "answerKey의 모든 요소(observationElements·medicationElements·sbarElements 각 영역)의 동의어 중 하나가 "
            + "관련 있는 메모 글에 글자 그대로 있어야 하고, '발언 인용' 동의어는 메모의 큰따옴표 안 환자 말에 있어야 한다.\n"
            + "(d) 이번 사건과 관련 없는 메모 2~3개를 섞고, 그런 메모에는 하나도 빠짐없이 반드시 \"irrelevant\":true와 "
            + "\"cues\"(그 메모에만 있는 낱말 2~4개)를 붙인다. irrelevant 표시가 없는 메모는 모두 이번 환자의 사건·인계·투약·"
            + "활력징후 메모여야 하고, 각 메모에 answerKey 동의어나 vitals 혈압 값(예: 118/76)이 하나 이상 있어야 한다. "
            + "다른 환자 일, 배식, 보호자 전화, 물품·비품 정리, 라운딩 특이사항 없음, 행정 업무처럼 이번 사건과 관계없는 메모를 "
            + "irrelevant 표시 없이 두지 않는다(이런 메모는 모두 irrelevant:true, 이 메모만 2~3개) "
            + "(예: 점심 배식, 보호자 전화로 면회 시간 문의, 다른 환자 채혈 지원). 관련 없는 메모에는 임상 수치를 쓰지 않는다. "
            + "cues 낱말은 그 메모에만 있는 구체적인 명사(예: 배식, 원무과, 면회, 혈당)로 고르고, "
            + "관련 있는 메모와 모범 기록 어디에도 쓰지 않는다(측정·침상·지원·확인·환자 같은 흔한 말 금지).\n"
            + "근무 시간: task에 쓴 근무(Day 07:00~15:30, Evening 15:00~23:30, Night 23:00~07:30, Night는 자정을 넘음) 안에서 모든 일이 일어난다. "
            + "근무 시작 인계, 사건 관찰, 환자 말, 간호 중재, PRN 투약, 재평가, 활력징후, 다음 근무 전달 메모와 observationLog, "
            + "modelAnswer.observationRecord.time, medicationRecord.administeredTime, reassessmentPlan의 시각이 모두 그 근무 시간 안이어야 하고, "
            + "observationRecord.shift와 observationLog의 shift는 task의 근무와 같다(예: Evening 근무면 사건을 15:00~23:30 안으로, 14:40 투약 금지). "
            + "sbarReport.recommendations의 time은 다음 근무에 할 일이므로 근무 끝 이후 시각, 정확히는 다음 근무 시간 안의 시각만 쓴다"
            + "(Day면 15:30~23:30, Evening이면 23:30~07:30, Night면 07:30~15:30). 내 근무 안의 시각(이미 지난 투약 포함)과 "
            + "다음 근무가 끝난 뒤의 시각(예: Evening 근무에서 다음 날 08:30)은 쓰지 않는다. 다음 근무 시간 안에 정규 투약 시각이 있으면 그 시각과 약명을, "
            + "없으면 다음 근무의 관찰 계획(시각)을 쓴다. 다음 근무 전달(NEXT_SHIFT) 메모에 쓰는 시각도 같은 기준이다. "
            + "관련 없는 메모의 시각도 케이스 근무 시간 안이어야 한다(Day 07:00~15:30, Evening 15:00~23:30, Night 23:00~07:30). "
            + "식사·투약 같은 일과는 그 근무 시간대에 맞는 것만 쓴다. 배식·식사 메모의 시각은 식사 시간대 안이어야 한다"
            + "(아침 06:30~09:00, 점심 11:00~13:30, 저녁 17:00~19:30; 예: 08:10 점심 배식 금지). Day는 아침·점심 배식, "
            + "Evening은 저녁 배식·취침 전 약, Night는 배식 없이 수면·라운딩. "
            + "Evening에 점심 배식, Night에 식사 배식, Day에 저녁 배식을 쓰지 않는다.\n"
            + "(e) 판단 표현(예: 협조적, 불안해 보임)은 메모에 써도 되지만 모범 기록에는 쓰지 않는다.\n"
            + "메모는 짧은 메모체(예: '장소. 본 행동을 그대로 짧게')로 쓴다. "
            + "모범 기록은 메모 문장을 그대로 옮기지 말고 필요한 사실만 골라 자연스러운 문장으로 새로 쓴다(환자 말 인용은 그대로 가능). "
            + "순서: 견본 순서대로 rawNotes와 modelAnswer를 먼저 쓰고 answerKey를 맨 끝에 쓴다. answerKey의 모든 동의어는 "
            + "앞에 쓴 rawNotes(관련 있는 메모)와 modelAnswer(observationRecord·sbarReport) 양쪽에 실제로 쓴 짧은 낱말(1~2 낱말, 긴 구절 금지)에서 "
            + "글자 그대로 고른다(예: 메모와 모범 기록에 '차분해짐'이라고 썼으면 재평가 결과=차분, '안정'을 쓰지 않았으면 '안정'을 동의어로 쓰지 않는다). "
            + "observationRecord.tags 값(불안 급증·PRN 투여 등)은 화면 분류일 뿐이라 메모에 없으면 동의어로 쓰지 않는다. "
            + "answerKey를 다 쓴 뒤 동의어 하나하나를 rawNotes 글에서 찾아보고, 없으면 메모에 실제로 있는 낱말로 바꾼다. "
            + "답하기 전에 observationElements·medicationElements·sbarElements의 요소 하나하나가 메모 글에 글자 그대로 있는지, "
            + "모범 기록(observationRecord·sbarReport)에도 글자 그대로 있는지, "
            + "관계없는 메모마다 irrelevant:true와 cues가 있는지, 환자 말에 말줄임표와 낱말 되풀이가 있는지 확인한다.\n"
            + "날짜: task의 근무 날짜(yyyy-MM-dd) = patient.admissionDate + (patient.hospitalDay − 1)일이다(입원한 날이 1일째). "
            + "메모에 입원 일수를 쓰면 hospitalDay와 같아야 한다(예: hospitalDay 10이면 '입원 10일째').\n"
            + "task에는 근무 날짜·근무 구분·시간, '아래 메모에서 필요한 사실만 골라 (1) 사건의 관찰 기록 1건 (2) PRN 투약 기록 1건 "
            + "(3) 근무 끝 SBAR 인계를 작성' 안내만 쓰고, 사건 내용이나 정답은 쓰지 않는다.\n";

    /** 생성 응답의 형식 견본 (값은 자리 표시일 뿐 임상 값이 아님. 특정 증상 낱말은 넣지 않는다, D41). */
    static final String TEMPLATE = """
            {"title":"짧은 제목","difficulty":"기본","objectives":["학습 목표"],
             "patient":{"name":"가상 이름","age":30,"sex":"F","patientNo":"SIM-G01","room":"000호",
                        "diagnosis":"진단명","admissionType":"동의입원","admissionDate":"2026-10-11","hospitalDay":10},
             "adr":{"allergies":["없음"],"adverseReactions":[]},
             "orders":[{"orderId":"G-REG1","type":"REGULAR","drugName":"허용 약명","dose":"숫자","unit":"mg","route":"PO",
                        "frequency":"1일 N회","scheduleTimes":["08:30"]},
                       {"orderId":"G-PRN1","type":"PRN","drugName":"허용 약명","dose":"숫자","unit":"mg","route":"PO",
                        "frequency":"필요 시","prnIndication":"불안·초조 시"}],
             "vitals":[{"measurementId":"V1","time":"HH:mm","systolic":0,"diastolic":0,"pulse":0,"respiration":0,"temperature":0.0,"spo2":0},
                       {"measurementId":"V2","time":"HH:mm","systolic":0,"diastolic":0,"pulse":0,"respiration":0,"temperature":0.0,"spo2":0}],
             "observationLog":[{"time":"HH:mm","shift":"DAY","tags":["기타"],"narrative":"사건 전 관찰 문장"},
                               {"time":"HH:mm","shift":"DAY","tags":["안정 회복"],"narrative":"재평가 결과 문장"}],
             "task":"2026-10-20 Day 근무(07:00~15:30). 아래 메모에서 필요한 사실만 골라 (1) … (2) … (3) …",
             "rawNotes":[{"time":"07:20","kind":"HANDOFF","text":"인계 받음. 진단·입원 일수·현재 처방 메모"},
                         {"time":"09:25","kind":"EVENT","text":"장소. 관찰한 행동 메모"},
                         {"time":"09:26","kind":"SPEECH","text":"말 걸었더니 → \\"두서없는 환자 말 원문\\""},
                         {"time":"09:27","kind":"INTERVENTION","text":"1:1로 조용한 곳에서 한 간호 중재 메모 + 그때 한 환자 말 \\"끊기고… 되풀이되는, 되풀이되는 말 원문\\""},
                         {"time":"09:30","kind":"PRN","text":"중재 뒤에도 계속되어 PRN 약명 용량 경로 투여, 사유, 구강 확인 메모"},
                         {"time":"10:00","kind":"REASSESS","text":"투여 30분 뒤 재평가 결과 메모"},
                         {"time":"11:30","kind":"VITALS","text":"활력징후 메모(vitals와 같은 값)"},
                         {"time":"12:10","kind":"IRRELEVANT","text":"점심 배식 도움 같은 관련 없는 메모","irrelevant":true,"cues":["점심","배식"]},
                         {"time":"13:20","kind":"IRRELEVANT","text":"보호자 전화 같은 관련 없는 메모","irrelevant":true,"cues":["보호자","면회"]},
                         {"time":"15:10","kind":"NEXT_SHIFT","text":"다음 근무에 넘길 일 메모(정규 투약 시각·관찰)"}],
             "modelAnswer":{"observationRecord":{"time":"HH:mm","shift":"DAY","tags":["불안 급증","PRN 투여"],
                                                 "narrative":"장소·행동·\\"환자 발언\\"·간호·투약(약명 용량 경로 시각)·재평가 시각을 담은 관찰 문장",
                                                 "intervention":"한 간호"},
                            "medicationRecord":{"orderId":"G-PRN1","drugName":"영문약명","dose":"숫자","unit":"mg","route":"PO",
                                                "administeredTime":"HH:mm","result":"GIVEN","reason":"투약 사유(관찰한 행동)",
                                                "orderBasis":"PRN 처방(…)","oralCheck":true,"reassessmentPlan":"HH:mm 재평가"},
                            "sbarReport":{"situation":"…","background":"…","assessment":"…",
                                          "recommendations":[{"time":"16:00","intervention":"…"},{"time":"18:00","intervention":"… 관찰"}]}},
             "answerKey":{"observationElements":["장소=장소 낱말|다른 표현","행동=관찰한 행동 낱말|다른 표현","발언 인용=환자 말 핵심 낱말|다른 낱말","간호=1:1|일대일|지지|조용한 곳","투약=한글약명|영문약명&1mg|1 mg&PO|경구","재평가=30분|재평가"],
                          "medicationElements":["약명=영문약명|한글약명","용량=숫자","단위=mg","경로=PO|경구","시각=HH:mm"],
                          "sbarElements":{"situation":["사건=사건 핵심 낱말|다른 표현","PRN 투여=prn|한글약명|영문약명"],"background":["진단=진단명","입원 N일=N일","현재 처방=정규약 한글명|정규약 영문명"],"assessment":["재평가 결과=재평가 수치 표기|다른 표기","재평가 뒤 상태=메모와 모범 SBAR에 쓴 낱말"],"recommendation":["HH:mm 정규 투약=HH:mm&정규약 한글명|정규약 영문명","다음 근무 관찰=관찰"]}}}
            """;

    /**
     * 이번 요청의 환자·사건 조건. 매번 성별·나이·사건 장소를 바꿔 같은 환자가 반복되지 않게 한다 (polish 11).
     * 기본 케이스(PC-01)의 이름·나이·병실은 쓰지 못하게 알린다.
     */
    String conditions() {
        return conditions(History.EMPTY);
    }

    /**
     * 사건을 둘 시각 범위 (5분 단위). Day 08:00~13:00, Evening 16:00~17:30(저녁 일과 전),
     * 수면 감소처럼 늦은 상황은 Evening 20:30~21:30. R 행은 어느 경우든 다음 근무 시간의 일만 쓴다.
     */
    static String eventTime(app.domain.Shift shift, boolean late, java.util.Random random) {
        int start, end; // 분
        switch (shift) {
            case EVENING -> { start = late ? 20 * 60 + 30 : 16 * 60; end = late ? 21 * 60 + 30 : 17 * 60 + 30; }
            case NIGHT -> { start = 60; end = 5 * 60; }
            default -> { start = 8 * 60; end = 13 * 60; }
        }
        int t = start + 5 * random.nextInt((end - start) / 5 + 1);
        return String.format("%02d:%02d", (t / 60) % 24, t % 60);
    }

    /** 이번 진단에 쓰는 약만 보낸다 (진단을 정하지 않았으면 전체). 요청을 짧게 하고 다른 진단의 약을 쓰지 않게 한다 */
    List<AllowedDrug> drugsForPlan() {
        List<AllowedDrug> all = validator.allowedDrugs().all();
        if (plannedDx == null) return all;
        List<String> names = plannedDx.drugNames();
        List<AllowedDrug> out = all.stream().filter(d -> names.stream().anyMatch(n -> n.equalsIgnoreCase(d.name()))).toList();
        return out.isEmpty() ? all : out;
    }

    /** 진단별 쓸 약 안내 (정규약·PRN, 진단별 1일 용량 범위, 부가요법) */
    String drugRule() {
        if (plannedDx == null) return "";
        StringBuilder sb = new StringBuilder("이 진단에 쓸 수 있는 정규약: ");
        List<String> regs = new ArrayList<>();
        for (var r : plannedDx.regular()) {
            String t = r.drug();
            if (r.minDailyDose() != null || r.maxDailyDose() != null) {
                t += "(1일 " + (r.minDailyDose() == null ? "" : fmtNum(r.minDailyDose())) + "~" + (r.maxDailyDose() == null ? "" : fmtNum(r.maxDailyDose())) + "mg)";
            }
            if (!r.requires().isEmpty()) t += "(" + String.join("·", r.requires()) + "와 함께 쓰는 부가요법만)";
            var ad = validator.allowedDrugs().find(r.drug());
            if (ad.isPresent() && !ad.get().timeRules().isEmpty()) {
                t += "(투약 시각: " + String.join(" / ", ad.get().timeRules().stream()
                        .map(x -> x.label() + " " + CaseValidator.windowsText(x)).toList()) + ")";
            }
            regs.add(t);
        }
        sb.append(String.join(", ", regs)).append(". ");
        sb.append(plannedDx.prn().isEmpty() ? "PRN 처방은 두지 않는다. " : "PRN: " + String.join(", ", plannedDx.prn()) + ". ");
        sb.append("다른 약은 쓰지 않는다.\n");
        return sb.toString();
    }

    private static String fmtNum(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    /**
     * 관찰 중심 틀의 투약 계획 (D43): 정규약, 1일 횟수, 근무, 이번 근무의 투약 시각, 사건 시각(투약 30~60분 전), 처방 시각 안내.
     */
    record MedPlan(String drug, int times, app.domain.Shift shift, String medTime, String eventTime, String drugText) {}

    /** 이번 요청의 투약 계획 (테스트·확인용) */
    private MedPlan plannedMed;

    MedPlan plannedMed() { return plannedMed; }

    /** 근무마다 관찰 중심 틀의 투약을 둘 수 있는 범위 (사건·재평가가 근무 안에 들어가게) */
    static int[] medRange(app.domain.Shift s) {
        return s == app.domain.Shift.EVENING ? new int[] {16 * 60, 22 * 60 + 30} : new int[] {8 * 60, 14 * 60};
    }

    /**
     * 정규약을 고르고 허가 투약 시간대(allowed-drugs.json timeRules) 안에서 이번 근무의 투약 시각을 정한다.
     * 시각 조건이 없는 약은 Day·Evening 근무 범위 안 아무 때나. 5분 단위.
     */
    MedPlan planMedication(Diagnoses.Diagnosis dx) {
        var reg = dx.regular().get(random.nextInt(dx.regular().size()));
        AllowedDrug d = validator.allowedDrugs().find(reg.drug()).orElse(null);
        double minDaily = reg.minDailyDose() != null ? reg.minDailyDose() : d != null && d.minDailyDose() != null ? d.minDailyDose() : 0;
        AllowedDrug.TimeRule rule = d == null ? null : d.timeRules().stream()
                .filter(r -> r.maxDailyDose() == null || r.maxDailyDose() + 1e-9 >= minDaily).findFirst().orElse(null);
        List<int[]> options = new ArrayList<>(); // {근무 순번, 시작, 끝, 시간대 순번}
        app.domain.Shift[] shifts = {app.domain.Shift.DAY, app.domain.Shift.EVENING};
        for (int si = 0; si < shifts.length; si++) {
            int[] range = medRange(shifts[si]);
            if (rule == null) {
                options.add(new int[] {si, range[0], range[1], -1});
                continue;
            }
            for (int k = 0; k < rule.windows().size(); k++) {
                DoseWindows.Window w = DoseWindows.get(rule.windows().get(k));
                if (w == null) continue;
                int a = Math.max(range[0], w.start()), b = Math.min(range[1], w.end());
                if (a <= b) options.add(new int[] {si, a, b, k});
            }
        }
        int[] o = options.get(random.nextInt(options.size()));
        int med = o[1] + 5 * random.nextInt((o[2] - o[1]) / 5 + 1);
        int event = med - 30 - 5 * random.nextInt(7);
        String medTime = DoseWindows.hhmm(med);
        String text = "정규약: " + reg.drug() + " 하나만 쓴다(다른 정규약을 함께 처방하지 않는다)";
        if (rule != null) {
            text += " (허가 용법 '" + rule.label() + "': 1일 " + rule.times() + "회, scheduleTimes는 " + CaseValidator.windowsText(rule)
                    + " 안에서 이른 순서로, 그중 하나는 " + medTime + ")";
        } else {
            text += " (scheduleTimes에 " + medTime + " 포함)";
        }
        return new MedPlan(reg.drug(), rule == null ? 1 : rule.times(), shifts[o[0]], medTime, DoseWindows.hhmm(event), text + ".\n");
    }

    /** 관찰 중심 틀 안내 (D43): 지시문의 PRN 자리를 근무 중 정규 투약 1건으로 바꿔 읽게 한다 */
    static String observationFrame(String medTime) {
        return "사건 틀: 관찰 중심(정규 투약). 이번 케이스에는 PRN 처방과 PRN 메모를 두지 않는다. 지시문에서 'PRN 투약'이라고 한 자리는 모두 "
                + "'근무 중 정규 투약 1건'으로 바꿔 읽는다: 메모 kind는 PRN 대신 MED(정규 투약)이고, 그 시각은 " + medTime
                + "이며 정규 처방 scheduleTimes에 " + medTime + "을 넣는다(사건 관찰·말·중재 뒤). "
                + "answerKey.medicationElements, observationElements의 '투약', modelAnswer.medicationRecord(orderId는 그 정규 처방, result GIVEN, "
                + "oralCheck true, reason은 '정규 투약')는 이 " + medTime + " 정규 투약이다. REASSESS 메모와 재평가 계획은 투약 20~60분 뒤 관찰 재확인"
                + "(예: 'HH:mm 재확인', 재평가 낱말 또는 재확인 낱말과 시각을 한 문장에)이다. sbarElements situation에는 'PRN 투여' 대신 "
                + "'정규 투약=한글약명|영문약명'을 쓴다. task의 (2)는 '정규 투약 기록 1건'으로 쓴다. "
                + "관찰 수치(척도 점수·체중 등)를 새로 지어내지 않고, 관찰한 행동·말·시각을 그대로 쓴다. "
                + "다음 정규 투약이 다음 근무 시간 밖(예: 다음 날)이면 R 행과 다음 근무 전달 메모에 그 투약을 쓰지 않고, "
                + "다음 근무 시간 안의 관찰 계획 시각을 쓴다. "
                + "sbarElements assessment 2개 중 하나는 반드시 투약 뒤 재확인(REASSESS 메모)의 시각을 쓴 재관찰 요소다"
                + "(예: REASSESS 메모가 '22:00 재확인, 침상에 누워 있음'이면 \"재관찰=22:00&재확인|재관찰\"). 모범 SBAR A에도 그 시각과 '재확인'을 쓴다. "
                + "척도 점수 같은 수치는 쓰지 않아도 된다.\n";
    }

    /** PRN 틀의 PRN 투약·재평가 시각 안내 (사건 35분 뒤 투약, 그 30분 뒤 재평가). 재평가 간격(20~60분)과 용량 불일치 실패를 줄인다 */
    static String prnTiming(String eventTime) {
        int t = Integer.parseInt(eventTime.substring(0, 2)) * 60 + Integer.parseInt(eventTime.substring(3));
        String prn = String.format("%02d:%02d", ((t + 35) / 60) % 24, (t + 35) % 60);
        String re = String.format("%02d:%02d", ((t + 65) / 60) % 24, (t + 65) % 60);
        return "PRN 시각: 가라앉지 않아 PRN을 주면 PRN 투약 메모·medicationRecord.administeredTime은 " + prn + ", 재평가(REASSESS) 메모와 재평가 계획은 "
                + re + "(투약 30분 뒤)로 쓴다. answerKey 투약 용량은 PRN 처방(orders의 PRN) 용량과 같은 값으로 쓴다.\n";
    }

    /** 다음 근무 시간에 정규 투약이 없는 예 (지시문 안내용) */
    static String noMedExample(app.domain.Shift shift) {
        return switch (shift) {
            case EVENING -> "Evening 근무면 리튬 08:30·하루 1번 약의 다음 날 시각은 다음 근무 시간 밖";
            case NIGHT -> "Night 근무면 저녁 18:30 투약은 다음 근무 시간 밖";
            default -> "Day 근무에서 하루 1번 아침 약의 다음 날 시각은 다음 근무 시간 밖";
        };
    }

    /** 근무 끝 시각 */
    static String shiftEnd(app.domain.Shift shift) {
        return switch (shift) {
            case EVENING -> "23:30";
            case NIGHT -> "07:30";
            default -> "15:30";
        };
    }

    /** 근무 이름과 시간 (task에 쓰는 표기) */
    static String shiftText(app.domain.Shift shift) {
        return switch (shift) {
            case EVENING -> "Evening 근무(15:00~23:30)";
            case NIGHT -> "Night 근무(23:00~07:30)";
            default -> "Day 근무(07:00~15:30)";
        };
    }

    /**
     * 이번 요청의 환자·사건 조건 (D41: 상황 유형과 근무도 프로그램이 고른다). 같은 사용자의 최근 상황 유형 3개는 피한다.
     */
    String conditions(History history) {
        String sex = random.nextBoolean() ? "F" : "M";
        java.util.Set<String> avoid = new java.util.HashSet<>(recentPlaces);
        avoid.addAll(requestedPlaces);
        String place = pick(PLACES, avoid);
        String surname = pick(SURNAMES, recentSurnames);
        String diagnosis = forcedDiagnosis != null ? forcedDiagnosis : pick(diagnoses.names(), recentDiagnoses.stream().limit(1).toList());
        plannedDx = diagnoses.find(diagnosis).orElse(null);
        int minAge = plannedDx == null || plannedDx.minAge() == null ? MIN_AGE : plannedDx.minAge();
        int maxAge = plannedDx == null || plannedDx.maxAge() == null ? MAX_AGE : plannedDx.maxAge();
        int age = minAge + random.nextInt(maxAge - minAge + 1);
        java.util.LinkedHashSet<String> avoidSituations = new java.util.LinkedHashSet<>(history.recentSituationIds());
        avoidSituations.addAll(recentSituations);
        List<String> recentThree = avoidSituations.stream().limit(RECENT_MAX).toList();
        // 관찰 중심 틀(D43): 정규약을 먼저 고르고 그 약의 허가 투약 시간대 안에서 투약 시각과 근무를 정한다
        MedPlan med = plannedDx != null && plannedDx.observation() ? planMedication(plannedDx) : null;
        plannedMed = med;
        plannedSituation = med == null ? situations.pick(diagnosis, recentThree, random).orElse(null)
                : situations.pick(diagnosis, recentThree, random, med.shift().name())
                        .or(() -> situations.pick(diagnosis, recentThree, random)).orElse(null);
        List<String> shifts = plannedSituation == null ? Situations.Situation.DEFAULT_SHIFTS : plannedSituation.shifts();
        plannedShift = med != null ? med.shift() : app.domain.Shift.valueOf(shifts.get(random.nextInt(shifts.size())));
        if (plannedSituation != null) remember(recentSituations, plannedSituation.id());
        String room;
        do {
            room = (2 + random.nextInt(6)) + "0" + (1 + random.nextInt(8)) + "호";
        } while (recentRooms.contains(room));
        remember(recentDiagnoses, diagnosis);
        plannedDiagnosis = diagnosis;
        remember(requestedPlaces, place);
        remember(recentSurnames, surname);
        // 사건 시각도 매번 다르게 (프로그램이 고른 근무 안, 5분 단위)
        String time = med != null ? med.eventTime()
                : eventTime(plannedShift, plannedSituation != null && plannedSituation.id().equals("MANIC_SLEEP"), random);
        plannedMedTime = med == null ? null : med.medTime();
        // 근무 날짜(2026년 안)와 입원 일수(3~30일)는 프로그램이 정한다 (D38). 결과에도 이 값을 덮어쓴다
        java.time.LocalDate first = java.time.LocalDate.of(SHIFT_YEAR, 1, 1);
        plannedShiftDate = first.plusDays(random.nextInt(first.lengthOfYear()));
        plannedHospitalDay = MIN_HOSPITAL_DAY + random.nextInt(MAX_HOSPITAL_DAY - MIN_HOSPITAL_DAY + 1);
        java.time.LocalDate admission = plannedShiftDate.minusDays(plannedHospitalDay - 1L);
        StringBuilder sb = new StringBuilder("이번 환자 조건: 성별 ").append(sex).append(", 나이 ").append(age)
                .append("세, 성씨 ").append(surname).append(", 사건 장소 ").append(place)
                .append(", 사건 시각 ").append(time).append(" 무렵, 병실 ").append(room).append(", 진단 ").append(diagnosis).append(".\n")
                .append("근무 날짜 ").append(plannedShiftDate).append("(task 맨 앞에 이 날짜를 쓴다), 입원 일수 ").append(plannedHospitalDay)
                .append("일(patient.hospitalDay = ").append(plannedHospitalDay).append(", patient.admissionDate = ").append(admission)
                .append("). 메모에 입원 일수를 쓰면 '입원 ").append(plannedHospitalDay).append("일째'로 쓴다.\n")
                .append("근무: ").append(shiftText(plannedShift)).append(" (task에 이 근무를 쓰고, 모든 사건·메모를 이 근무 안에 둔다. shift 값은 ")
                .append(plannedShift).append(").\n")
                .append("SBAR R 행 시각: 다음 근무 시간(").append(CaseValidator.nextShiftRange(plannedShift))
                .append(") 안의 시각만 쓴다(사건 시각 ").append(time).append("이 속한 내 근무 안의 시각, 이미 지난 투약 시각, 그 뒤의 시각은 쓰지 않는다). ")
                .append("다음 근무 전달 메모에 쓰는 시각도 같다. ")
                .append("다음 근무 시간 안에 정규 투약 시각이 없으면(예: ").append(noMedExample(plannedShift))
                .append(") 투약을 R 행·R 요소·다음 근무 전달 메모에 쓰지 않고, sbarElements recommendation은 그 시간 안의 관찰 계획 1~2개")
                .append("(각각 시각 포함, 예: \"01:00 수면 관찰=01:00&수면\")로 쓴다. 견본의 'HH:mm 정규 투약' 요소는 빼고 '없음' 같은 빈 요소를 쓰지 않는다. 그 시각과 낱말은 다음 근무 전달(NEXT_SHIFT) 메모와 모범 R 행에 글자 그대로 쓴다.\n");
        if (med != null) sb.append(observationFrame(plannedMedTime)).append(med.drugText());
        else if (plannedDx != null && !plannedDx.prn().isEmpty()) sb.append(prnTiming(time));
        if (plannedSituation != null) {
            sb.append("상황 유형: ").append(plannedSituation.name()).append(plannedSituation.recovery() ? " (진단은 그대로, 회복기 환자)" : "")
                    .append(". 장면: ").append(plannedSituation.scene()).append(". ")
                    .append("관찰 행동·환자 말·사건 낱말은 이 상황에 맞게 새로 정하고, 다른 상황의 흔한 증상을 섞지 않는다. ")
                    .append(plannedDx != null && plannedDx.observation()
                            ? "사건 틀: 관찰 → 말 걸기 → 간호 중재 → 정규 투약 → 투약 뒤 관찰 재확인.\n"
                            : "사건 틀은 그대로: 관찰 → 말 걸기 → 간호 중재 → 가라앉지 않으면 PRN(처방 사유에 맞을 때) → 재평가.\n");
        }
        sb
                .append("이름(위 성씨로 시작)·환자 발언은 매번 새로 정한다(흔한 예시 반복 금지). 병실·진단은 위 조건을 그대로 쓴다. ")
                .append("진단은 위 진단 이름 그대로 쓴다(옛 이름·다른 표기 금지). ")
                .append("나이는 ").append(minAge).append("~").append(maxAge).append("세.\n")
                .append(drugRule());
        if (!recentNames.isEmpty()) {
            sb.append("최근에 만든 이름은 쓰지 않는다: ").append(String.join(", ", recentNames)).append(".\n");
        }
        PatientCase base = baseCase();
        if (base != null && base.patient() != null) {
            sb.append("금지: 이름 '").append(base.patient().name()).append("', 나이 ").append(base.patient().age())
                    .append("세, 병실 '").append(base.patient().room()).append("' (기본 케이스와 같은 값).\n");
        }
        return sb.toString();
    }

    /** 생성 케이스가 기본 케이스와 같은 이름·나이·병실이거나 나이 범위를 벗어나면 문제로 알린다. */
    List<String> diversityProblems(PatientCase c) {
        List<String> out = new ArrayList<>();
        if (c.patient() == null) return out;
        Integer age = c.patient().age();
        int minAge = plannedDx == null || plannedDx.minAge() == null ? MIN_AGE : plannedDx.minAge();
        int maxAge = plannedDx == null || plannedDx.maxAge() == null ? MAX_AGE : plannedDx.maxAge();
        if (age == null || age < minAge || age > maxAge) {
            out.add("patient.age는 " + minAge + "~" + maxAge + "세여야 함");
        }
        String name = c.patient().name();
        if (name == null || !name.matches("[가-힣]{2,4}")) {
            out.add("patient.name은 한글 2~4자의 가상 이름이어야 함(현재 '" + name + "', 'OO'·'○○' 같은 가림 표시 금지) — 고치는 법: 요청한 성씨로 시작하는 새 이름을 쓴다");
        }
        if (c.patient().name() != null && recentNames.stream().anyMatch(n -> same(n, c.patient().name()))) {
            out.add("patient.name이 최근에 만든 환자와 같음: " + c.patient().name());
        }
        if (c.patient().room() != null && recentRooms.stream().anyMatch(x -> same(x, c.patient().room()))) {
            out.add("patient.room이 최근 케이스와 같음: " + c.patient().room() + ", 요청한 병실을 쓴다");
        }
        // 요청한 근무와 다른 근무를 써도 근무 안에서 앞뒤가 맞으면 받아들인다 (근무 검사는 CaseValidator, D40)
        String place = placeOf(c);
        if (place != null && recentPlaces.stream().anyMatch(x -> same(x, place))) {
            out.add("answerKey 장소(" + place + ")가 최근 케이스와 같음, 요청한 사건 장소를 쓴다");
        }
        PatientCase base = baseCase();
        if (base != null && base.patient() != null) {
            var b = base.patient();
            if (same(b.name(), c.patient().name())) out.add("patient.name이 기본 케이스와 같음");
            if (b.age() != null && b.age().equals(age)) out.add("patient.age가 기본 케이스와 같음");
            if (same(b.room(), c.patient().room())) out.add("patient.room이 기본 케이스와 같음");
        }
        return out;
    }

    /** 정답 키 '장소'의 첫 동의어 (없으면 null). */
    static String placeOf(PatientCase c) {
        if (c.answerKey() == null) return null;
        return app.scoring.ElementPattern.parseAll(c.answerKey().observationElements()).stream()
                .filter(e -> e.label().equals("장소")).map(app.scoring.ElementPattern::expected).findFirst().orElse(null);
    }

    /** 최근 목록에 없는 후보를 무작위로 고른다 (모두 최근이면 아무거나). */
    private String pick(List<String> all, java.util.Collection<String> recent) {
        List<String> left = all.stream().filter(x -> !recent.contains(x)).toList();
        List<String> from = left.isEmpty() ? all : left;
        return from.get(random.nextInt(from.size()));
    }

    private static void remember(java.util.ArrayDeque<String> list, String v) {
        if (v == null) return;
        list.remove(v);
        list.addFirst(v);
        while (list.size() > RECENT_MAX) list.removeLast();
    }

    /** 생성에 성공한 케이스의 이름을 기억한다 (다음 생성에서 피한다). */
    private void remember(PatientCase c) {
        if (c.patient() != null) {
            remember(recentNames, c.patient().name());
            remember(recentRooms, c.patient().room());
        }
        remember(recentPlaces, placeOf(c));
        recentCases.addFirst(c);
        while (recentCases.size() > RECENT_MAX) recentCases.removeLast();
    }

    private PatientCase baseCase() {
        try {
            return loader.exists(FIXED_ID) ? loader.load(FIXED_ID) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.replaceAll("\\s+", "").equals(b.replaceAll("\\s+", ""));
    }

    String userPrompt(List<String> problems) {
        return userPrompt("", problems, null);
    }

    /**
     * 생성 요청 글. 다시 요청할 때는 직전 케이스(previous)와 문제 목록을 함께 보내, 처음부터 새로 만들지 않고
     * 문제만 고치게 한다(새로 만들면 고친 곳 대신 다른 곳이 어긋나는 일이 잦다).
     */
    String userPrompt(String conditions, List<String> problems, String previous) {
        StringBuilder sb = new StringBuilder("사건 유형: ").append(EVENT_ANXIETY_PRN).append('\n');
        sb.append(conditions);
        sb.append("허용 약물: ").append(new com.google.gson.Gson().toJson(drugsForPlan())).append('\n');
        if (!problems.isEmpty()) {
            sb.append("이전 응답의 문제를 고쳐 다시 만든다: ").append(String.join("; ", problems));
            if (previous != null) {
                sb.append("\n아래 이전 응답에서 위 문제만 고치고, 문제가 없는 부분(환자·메모·정답 키·모범 기록)은 그대로 둔 채 ")
                        .append("전체 JSON을 다시 답한다. 고친 뒤 다른 조건(메모 순서 섞임, 관련 없는 메모 표시, 정답 키 동의어가 메모에 있음, ")
                        .append("모범 기록은 메모를 그대로 옮기지 않음)이 깨지지 않았는지 확인한다.\n이전 응답: ").append(previous);
            }
        }
        return sb.toString();
    }
}
