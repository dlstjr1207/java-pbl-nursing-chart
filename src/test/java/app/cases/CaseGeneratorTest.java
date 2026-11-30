package app.cases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.ai.AiClient;
import app.ai.AiConfig;
import app.ai.AiTransport;
import app.domain.Attempt;
import app.domain.CaseSource;
import app.domain.DomainJson;
import app.domain.PatientCase;
import app.storage.InMemoryAttemptRepository;
import app.ui.AppState;
import app.ui.HomeController;
import app.ui.Screen;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** T-31: CaseGenerator 검증 (S9). 실제 AI를 호출하지 않고 가짜 응답만 쓴다. 약물·값은 합성이다. */
class CaseGeneratorTest {

    static final AiConfig ON = new AiConfig("test", "fake-key", "fake-model", "http://fake.local/v1");
    static final AllowedDrugs ALLOWED = AllowedDrugs.load(
            CaseGeneratorTest.class.getClassLoader(), "cases/allowed-drugs-test.json");

    /** 준비한 응답을 차례로 돌려주는 가짜 전송 (다 쓰면 마지막 응답 반복) */
    /** 합성 케이스의 진단(합성 진단)과 테스트 약 (D43 진단 검사용) */
    static final Diagnoses TEST_DIAGNOSES = new Diagnoses(List.of(new Diagnoses.Diagnosis("합성 진단", List.of("옛 합성 진단"), "PRN", 20, 60,
            List.of(new Diagnoses.RegularDrug("테스트약A", null, null, null, null), new Diagnoses.RegularDrug("테스트약B", null, null, null, null),
                    new Diagnoses.RegularDrug("TestDrugA", null, null, null, null)),
            List.of("테스트약A", "테스트약B", "TestDrugA"), null, null)));
    /** 합성 진단의 상황 유형 (D41·D43) */
    static final Situations TEST_SITUATIONS = new Situations(List.of(
            new Situations.Situation("TEST_A", "합성 상황 A", null, List.of("합성 진단"), "합성 장면 A", null),
            new Situations.Situation("TEST_B", "합성 상황 B", null, List.of("합성 진단"), "합성 장면 B", null),
            new Situations.Situation("TEST_C", "합성 상황 C", null, List.of("합성 진단"), "합성 장면 C", null),
            new Situations.Situation("TEST_D", "합성 상황 D", null, List.of("합성 진단"), "합성 장면 D", null)));

    static final class Fake implements AiTransport {
        final List<String> contents = new ArrayList<>();
        final List<String> prompts = new ArrayList<>();
        boolean fail;
        int calls;

        @Override
        public String post(String url, String apiKey, String body) throws IOException {
            prompts.add(body);
            calls++;
            if (fail) throw new IOException("가짜 통신 실패");
            String c = contents.get(Math.min(calls - 1, contents.size() - 1));
            // 프로그램이 정한 입원 일수(D38)를 응답의 {DAY} 자리에 넣는다 (실제 AI가 요청대로 쓰는 것과 같게)
            var day = java.util.regex.Pattern.compile("입원 일수 (\\d+)일").matcher(body);
            c = c.replace("{DAY}", day.find() ? day.group(1) : "10");
            JsonObject msg = new JsonObject();
            msg.addProperty("content", c);
            JsonObject choice = new JsonObject();
            choice.add("message", msg);
            JsonArray choices = new JsonArray();
            choices.add(choice);
            JsonObject root = new JsonObject();
            root.add("choices", choices);
            return root.toString();
        }
    }

    /**
     * 합성 생성 응답. 정답 키(장소·발언·투약)와 브리핑이 맞고, 구조화된 모범 기록이 자기 정답 키로 100점이다.
     * 약명은 한글(테스트약A)·영어(TestDrugA) 둘 다, 경로는 PO|경구.
     */
    static String caseJson(String drug, String dose) {
        return """
            {"id":"GEN-1","title":"합성 생성","source":"FIXED",
             "patient":{"name":"가상환자","age":35,"room":"합성-1호","diagnosis":"합성 진단","admissionDate":"2026-10-11","hospitalDay":10},
             "briefing":"08:00 데이룸에서 서성이며 \\"무서워요\\"라고 말함.",
             "vitals":[{"time":"09:30","pulse":80},{"time":"10:30","pulse":82}],
             "observationLog":[{"time":"09:00","shift":"DAY","tags":["기타"],"narrative":"합성 관찰"},
                               {"time":"10:00","shift":"DAY","tags":["기타"],"narrative":"합성 관찰"}],
             "orders":[{"orderId":"O1","type":"REGULAR","drugName":"%1$s","dose":"%2$s","unit":"mg","route":"PO","scheduleTimes":["08:00"]}],
             "task":"2026-10-20 Day 근무. 합성 과제",
             "rawNotes":[{"time":"07:10","kind":"HANDOFF","text":"인계. 합성 진단 입원 {DAY}일째, 정규약 %1$s 아침"},
                         {"time":"07:50","kind":"EVENT","text":"데이룸 왔다갔다 \\"무, 무서워요… 무서워\\""},
                         {"time":"08:00","kind":"PRN","text":"%1$s %2$smg PO 줌"},
                         {"time":"08:40","kind":"REASSESS","text":"재평가 안정, 불안 줄어듦 VAS 2, RASS 0"},
                         {"time":"07:55","kind":"SPEECH","text":"데이룸 구석. \\"여기… 여기 있어도 돼요?\\""},
                         {"time":"07:58","kind":"INTERVENTION","text":"데이룸 옆 조용한 곳에서 1:1 대화"},
                         {"time":"09:00","kind":"NEXT_SHIFT","text":"16:00 %1$s 정규 투약, 다음 근무 관찰 부탁"},
                         {"time":"12:00","kind":"IRRELEVANT","text":"점심 배식","irrelevant":true,"cues":["점심","배식"]},
                         {"time":"13:00","kind":"IRRELEVANT","text":"보호자 전화 면회 문의","irrelevant":true,"cues":["보호자","면회"]}],
             "answerKey":{"observationElements":["장소=데이룸","발언 인용=무서워","투약=%1$s|TestDrugA&%2$smg|%2$s mg&PO|경구"],
                          "medicationElements":["약명=%1$s|TestDrugA","용량=%2$s","단위=mg","경로=PO|경구","시각=08:00"],
                          "sbarElements":{"situation":["불안 사건=불안","PRN 투여=%1$s|TestDrugA"],"background":["진단=합성 진단","입원 일수={DAY}일","현재 처방=%1$s|TestDrugA"],
                                          "assessment":["재평가 결과=안정","재평가 수치=vas 2|rass 0"],"recommendation":["16:00 정규 투약=16:00&%1$s|TestDrugA","다음 근무 관찰=관찰"]}},
             "modelAnswer":{"observation":"합성 모범","medication":"합성 모범","sbar":"S: 합성",
               "observationRecord":{"time":"08:00","shift":"DAY","tags":["불안 급증"],
                 "narrative":"데이룸에서 서성이며 \\"무서워요\\"라고 말함. 08:00 %1$s %2$smg 경구 투여함. 08:30 재평가 예정.",
                 "intervention":"1:1로 조용한 곳에서 대화함"},
               "medicationRecord":{"orderId":"O1","drugName":"%1$s","dose":"%2$s","unit":"mg","route":"PO","administeredTime":"08:00",
                 "result":"GIVEN","reason":"정규 투약","orderBasis":"정규 처방","oralCheck":true,"reassessmentPlan":"08:30 재평가"},
               "sbarReport":{"situation":"08:00 불안으로 서성여 %1$s %2$smg PO 투여함","background":"35세, 합성 진단으로 입원 {DAY}일째. 현재 처방 %1$s","assessment":"08:30 재평가 VAS 2, 안정됨",
                 "recommendations":[{"time":"16:00","intervention":"%1$s 정규 투약"},{"time":"16:30","intervention":"불안 재발 관찰"}]}}}
            """.formatted(drug, dose);
    }

    static CaseGenerator generator(AiConfig cfg, Fake f, AllowedDrugs allowed, int max) {
        return new CaseGenerator(new AiClient(cfg, f), new CaseValidator(allowed),
                new CaseLoader(CaseGeneratorTest.class.getClassLoader()), max).withPause(ms -> { }) // 실패 뒤 쉬기 없이
                .withDiagnoses(TEST_DIAGNOSES).withSituations(TEST_SITUATIONS);
    }

    @Test
    void 근무_날짜와_입원_일수는_프로그램이_정해_결과에_덮어쓴다() {
        // D38: 근무 날짜는 2026년 안, 입원 일수는 3~30일 무작위. 입원일 = 근무 날짜 − (입원 일수 − 1)
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int seed = 1; seed <= 3; seed++) {
            Fake f = new Fake();
            f.contents.add(caseJson("테스트약A", "3")); // 응답은 2026-10-20, 10일째
            CaseGenerator g = new CaseGenerator(new AiClient(ON, f), new CaseValidator(ALLOWED),
                    new CaseLoader(CaseGeneratorTest.class.getClassLoader()), 3, new java.util.Random(seed))
                    .withDiagnoses(TEST_DIAGNOSES).withSituations(TEST_SITUATIONS);
            CaseGenerator.Result r = g.generate();
            assertTrue(r.generated(), r.problems().toString());
            java.time.LocalDate shift = g.plannedShiftDate();
            int day = g.plannedHospitalDay();
            assertEquals(2026, shift.getYear());
            assertTrue(day >= 3 && day <= 30, "입원 일수 " + day);
            assertEquals(day, r.patientCase().patient().hospitalDay());
            assertEquals(shift.minusDays(day - 1L).toString(), r.patientCase().patient().admissionDate());
            assertTrue(r.patientCase().task().startsWith(shift + " Day 근무"), r.patientCase().task());
            assertTrue(f.prompts.get(0).contains("근무 날짜 " + shift) && f.prompts.get(0).contains("입원 일수 " + day + "일"));
            seen.add(shift + "/" + day);
        }
        assertEquals(3, seen.size()); // 시드가 다르면 날짜도 다르다
    }

    @Test
    void 생성_시도마다_몇_번째인지_알린다() {
        Fake f = new Fake();
        f.contents.add(caseJson("없는약", "3"));
        f.contents.add(caseJson("테스트약A", "3"));
        List<Integer> seen = new ArrayList<>();
        CaseGenerator.Result r = generator(ON, f, ALLOWED, CaseGenerator.DEFAULT_MAX_ATTEMPTS).generate(seen::add);
        assertTrue(r.generated());
        assertEquals(List.of(1, 2), seen);
        assertEquals(5, CaseGenerator.DEFAULT_MAX_ATTEMPTS);
        assertEquals("AI가 새 케이스를 만드는 중입니다 · 생성 중 (2/5)",
                new app.ui.HomeController(new app.ui.AppState(), new CaseLoader(CaseGeneratorTest.class.getClassLoader()),
                        generator(ON, f, ALLOWED, 5)).generatingText(2));
    }

    @Test
    void 정상_응답은_AI_생성_케이스로_쓴다() {
        Fake f = new Fake();
        f.contents.add("```json\n" + caseJson("테스트약A", "3") + "\n```");
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(CaseSource.AI_GENERATED, r.patientCase().source()); // 응답이 FIXED라 해도 고정
        assertNotNull(r.patientCase().answerKey()); // 같은 규칙으로 채점하기 위해 정답 키를 유지
        assertEquals(1, f.calls);
        assertTrue(f.prompts.get(0).contains("테스트약A")); // 허용 약물을 요청에 보냄
    }

    @Test
    void 위반_응답은_버리고_다시_요청해_통과하면_쓴다() {
        Fake f = new Fake();
        f.contents.add(caseJson("없는약", "3"));      // 목록 밖 약물
        f.contents.add(caseJson("테스트약A", "99"));  // 용량 범위 밖
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(3, f.calls);
        assertTrue(f.prompts.get(1).contains("허용 약물 목록에 없음")); // 위반 이유를 알려 줌
        // 처음부터 새로 만들지 않고 직전 케이스를 고치게 한다
        assertTrue(f.prompts.get(1).contains("위 문제만 고치고"));
        assertTrue(f.prompts.get(1).contains("이전 응답:") && f.prompts.get(1).contains("없는약"));
        assertFalse(f.prompts.get(0).contains("이전 응답:")); // 첫 요청에는 없음
    }

    @Test
    void 형식_오류_뒤에는_직전_응답_없이_다시_요청한다() {
        Fake f = new Fake();
        f.contents.add("JSON이 아님");
        f.contents.add(caseJson("테스트약A", "3"));
        assertTrue(generator(ON, f, ALLOWED, 2).generate().generated());
        assertTrue(f.prompts.get(1).contains("JSON 형식 오류"));
        assertFalse(f.prompts.get(1).contains("이전 응답:"));
    }

    @Test
    void 형식_오류와_필수_항목_누락은_한도_후_기본_케이스로_돌아간다() {
        Fake f = new Fake();
        f.contents.add("JSON이 아님");
        f.contents.add("{\"title\":\"x\"}");
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 2).generate();
        assertFalse(r.generated());
        assertEquals(2, f.calls);
        assertEquals("PC-01", r.patientCase().id()); // 기본 케이스(PC-01)로 돌아감
        assertTrue(r.message().contains("기본 케이스"));
        assertFalse(r.problems().isEmpty());
    }

    @Test
    void 통신_실패도_한도_후_기본_케이스로_돌아간다() {
        Fake f = new Fake();
        f.fail = true;
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 2).generate();
        assertFalse(r.generated());
        assertEquals(2, f.calls);
    }

    @Test
    void 키가_없거나_허용_약물이_비어_있으면_호출_없이_기본_케이스다() {
        Fake f = new Fake();
        CaseGenerator noKey = generator(AiConfig.disabled(), f, ALLOWED, 3);
        assertFalse(noKey.available());
        assertFalse(noKey.generate().generated());
        CaseGenerator noDrugs = generator(ON, f, new AllowedDrugs(List.of()), 3);
        assertFalse(noDrugs.available());
        assertTrue(noDrugs.unavailableReason().contains("허용 약물"));
        assertFalse(noDrugs.generate().generated());
        assertEquals(0, f.calls);
    }

    @Test
    void 케이스를_JSON_파일로_내보내고_다시_읽는다(@TempDir Path dir) throws IOException {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        PatientCase c = generator(ON, f, ALLOWED, 1).generate().patientCase();
        Path file = dir.resolve("PC-01.json");
        CaseGenerator.export(c, file);
        PatientCase back = new CaseLoader().parse(Files.readString(file), "export");
        assertEquals(c, back);
    }

    @Test
    void 생성_케이스는_실습_기록에_원문이_저장되어_재현된다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        AppState state = new AppState();
        state.login("테스트");
        HomeController home = new HomeController(state, new CaseLoader(CaseGeneratorTest.class.getClassLoader()),
                generator(ON, f, ALLOWED, 3));
        assertTrue(home.aiGenerationAvailable());
        assertNull(home.startGeneratedPractice());
        assertEquals(Screen.PATIENT, state.current());
        assertTrue(state.notices().contains(AppState.AI_NOTICE));

        // 저장소를 거쳐 원문에서 같은 환자를 되살린다.
        PatientCase used = state.currentCase();
        InMemoryAttemptRepository repo = new InMemoryAttemptRepository();
        Attempt saved = repo.save(new Attempt(null, 1L, used.id(), used.source(), DomainJson.toJson(used),
                java.time.LocalDateTime.now(), null, null, null, null, null, null, null));
        assertEquals(used, CaseGenerator.restore(repo.findById(1L, saved.attemptId()).orElseThrow()));
        assertNull(CaseGenerator.restore(new Attempt(null, 1L, "demo", CaseSource.DEMO, null,
                java.time.LocalDateTime.now(), null, null, null, null, null, null, null)));
    }

    @Test
    void 생성이_실패하면_기본_케이스로_시작하고_안내를_준다() {
        Fake f = new Fake();
        f.contents.add("망가진 응답");
        AppState state = new AppState();
        state.login("테스트");
        HomeController home = new HomeController(state, new CaseLoader(CaseGeneratorTest.class.getClassLoader()),
                generator(ON, f, ALLOWED, 2));
        String notice = home.startGeneratedPractice();
        assertNotNull(notice);
        assertEquals("PC-01", state.currentCase().id());
        assertEquals(Screen.PATIENT, state.current());
    }

    @Test
    void 정답_키가_없거나_처방과_다르면_버린다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3").replaceAll(",\\s*\"answerKey\"[\\s\\S]*\\}\\}\\s*$", "}"));
        f.contents.add(caseJson("테스트약A", "3").replace("\"용량=3\"", "\"용량=4\""));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 2).generate();
        assertFalse(r.generated());
        assertTrue(f.prompts.get(1).contains("answerKey(정답 키) 누락"), f.prompts.get(1));
        assertTrue(String.join(" ", r.problems()).contains("처방(정규·PRN)의 약·용량과 다름"), r.problems().toString());
    }

    @Test
    void AI가_용량을_1점0으로_줘도_1로_정리해_저장하고_화면에도_정리된_값을_보인다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3.0"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 1).generate();
        assertTrue(r.generated(), r.problems().toString());
        var c = r.patientCase();
        assertEquals("3", c.orders().get(0).dose());
        assertTrue(c.answerKey().medicationElements().contains("용량=3"), c.answerKey().medicationElements().toString());
        assertTrue(c.answerKey().observationElements().stream().anyMatch(e -> e.contains("&3mg|3 mg&")),
                c.answerKey().observationElements().toString());
        assertEquals("3", c.modelAnswer().medicationRecord().dose());
        String shown = app.ui.MedicationController.orderSummary(c.orders().get(0));
        assertTrue(shown.contains("3mg") && !shown.contains("3.0"), shown);
        // 학생이 처방 표시와 다르게 "3.0mg"이라고 써도 감점되지 않는다
        var obs = new app.domain.ObservationEntry("08:00", app.domain.Shift.DAY, List.of("불안 급증"),
                "데이룸에서 서성이며 \"무서워요\"라고 말함. 08:00 테스트약A 3.0mg 경구 투여함.", null, null);
        var scored = app.scoring.Scorer.evaluate(c, List.of(obs), List.of(), null);
        assertTrue(scored.checks().stream().anyMatch(x -> x.targetRef().equals("observation.fact[투약]")
                && x.status() == app.domain.CheckStatus.PASS));
    }

    @Test
    void 생성_케이스도_PC01과_같은_규칙으로_채점한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 1).generate();
        assertTrue(r.generated());
        var med = new app.domain.MedicationRecord("O1", "테스트약A", "3", "mg", "PO", "08:00",
                app.domain.MedicationResult.GIVEN, null, "합성 근거", true, "합성 재평가");
        var scored = app.scoring.Scorer.evaluate(r.patientCase(), List.of(), List.of(med), null);
        assertEquals(25.0, scored.ruleScores().get("R7")); // 정답 키의 약명·용량·단위·경로·시각 모두 일치
        assertTrue(scored.ruleScores().containsKey("R2"));
    }

    @Test
    void 요청마다_환자_조건을_바꾸고_기본_케이스의_이름_나이_병실을_금지한다() {
        CaseGenerator g1 = new CaseGenerator(new AiClient(ON, new Fake()), new CaseValidator(ALLOWED),
                new CaseLoader(CaseGeneratorTest.class.getClassLoader()), 3, new java.util.Random(1));
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < 5; i++) seen.add(g1.conditions().lines().findFirst().orElse(""));
        assertTrue(seen.size() > 1, "조건이 매번 같으면 안 됨: " + seen);
        String c = g1.conditions();
        assertTrue(c.contains("금지: 이름 '김하늘', 나이 28세, 병실 '501-1호'"), c);
        assertTrue(c.contains("진단은 위 진단 이름 그대로 쓴다"), c); // D43: 진단은 diagnoses.json에서 고른다
    }

    @Test
    void 기본_케이스와_같은_이름이나_범위_밖_나이는_다시_요청한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("\"name\":\"가상환자\"", "\"name\":\"김하늘\""));
        f.contents.add(caseJson("테스트약A", "3").replace("\"age\":35", "\"age\":70"));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(3, f.calls);
        assertTrue(f.prompts.get(1).contains("patient.name이 기본 케이스와 같음"));
        assertTrue(f.prompts.get(2).contains("patient.age는 20~60세여야 함"));
    }

    @Test
    void 관찰_로그와_활력징후가_부족하면_다시_요청한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3").replace(",{\"time\":\"10:30\",\"pulse\":82}", ""));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertTrue(f.prompts.get(1).contains("vitals(활력징후) 2회 이상 필요 (현재 1회)"));
    }

    private static java.util.function.Supplier<java.time.LocalDateTime> at(String t) {
        return () -> java.time.LocalDateTime.parse(t);
    }

    @Test
    void 케이스_ID는_AI가_아니라_프로그램이_생성_시각으로_붙인다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3")); // 응답의 id는 "GEN-1"
        // 같은 가짜 응답을 쓰므로 '최근 이름 피하기'에 걸리지 않게 생성기를 매번 새로 만든다
        PatientCase a = generator(ON, f, ALLOWED, 3).withClock(at("2026-11-23T15:30:10")).generate().patientCase();
        PatientCase b = generator(ON, f, ALLOWED, 3).withClock(at("2026-11-23T15:30:50")).generate().patientCase(); // 같은 분
        PatientCase c = generator(ON, f, ALLOWED, 3).withClock(at("2026-11-23T16:05:00")).generate().patientCase();
        assertEquals("GEN-20261123-1530", a.id());
        assertEquals("GEN-20261123-1530-2", b.id());
        assertEquals("GEN-20261123-1605", c.id());
        // 과거 기록 목록에서 서로 구분된다
        var lines = java.util.stream.Stream.of(a, b, c)
                .map(x -> app.ui.ResultView.historyLine(new Attempt(1L, 1L, x.id(), CaseSource.AI_GENERATED, DomainJson.toJson(x),
                        null, java.time.LocalDateTime.parse("2026-11-23T17:00"), List.of(), List.of(), null, List.of(), 80.0, null)))
                .toList();
        assertEquals(3, new java.util.HashSet<>(lines).size(), lines.toString());
    }

    @Test
    void 생성_프롬프트는_학생이_담당_간호사_입장이고_정답_키는_한글_영어_PO_경구를_요구한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        generator(ON, f, ALLOWED, 3).generate();
        String prompt = f.prompts.get(0);
        assertTrue(prompt.contains("학생이 담당 간호사 입장이다"));
        assertTrue(prompt.contains("1:1로 조용한 곳에서 대화하며 안정을 도움"));
        assertTrue(prompt.contains("간호사에게 알리고"));
        assertTrue(prompt.contains("PO|경구"));
        assertTrue(prompt.contains("한글·영어"));
        // 원자료 메모: 환자 말은 끊기고 되풀이되게, 관계없는 메모에는 반드시 irrelevant와 cues
        assertTrue(prompt.contains("말줄임표(…)를 3번 이상"));
        assertTrue(prompt.contains("같은 낱말(2글자 이상)을 2~3번 되풀이"));
        assertTrue(prompt.contains("하나도 빠짐없이 반드시"));
        // D33: 모범 기록이 새 R4·R6·R9 기준을 만족하도록, 관련 없는 메모는 근무 시간대에 맞게
        assertTrue(prompt.contains("'재평가' 낱말과 시각을 한 문장에 함께"));
        assertTrue(prompt.contains("oralCheck true"));
        assertTrue(prompt.contains("sbarElements 해당 영역의 모든 요소 동의어"));
        // SBAR 요소는 PC-01만큼 구체적으로 (S 2, B 3, A 2(수치), R 2(다음 투약 시각))
        assertTrue(prompt.contains("sbarElements는 기본 케이스(PC-01)만큼 구체적이어야 한다"), prompt);
        assertTrue(prompt.contains("background 3개 이상(진단명, 입원 일수"), prompt);
        assertTrue(prompt.contains("Evening에 점심 배식"));
        // D34: 식사 시간대와 리튬 고정
        assertTrue(prompt.contains("아침 06:30~09:00, 점심 11:00~13:30, 저녁 17:00~19:30"));
        assertTrue(prompt.contains("정규 300mg PO 1일 3회"));
        // D36: 메모 종류·사건 흐름·날짜
        assertTrue(prompt.contains("EVENT ≤ SPEECH ≤ INTERVENTION ≤ PRN < REASSESS"));
        assertTrue(prompt.contains("투약 30분 뒤 재평가"));
        assertTrue(prompt.contains("patient.admissionDate + (patient.hospitalDay − 1)"));
        assertTrue(prompt.contains("(종류)를 붙인다"));
        assertTrue(prompt.contains("Day 07:00~15:30, Evening 15:00~23:30, Night 23:00~07:30"));
        assertFalse(prompt.contains("\\\"id\\\":\\\"GEN-1\\\"")); // 견본에 ID를 주지 않는다
    }

    @Test
    void 모범_기록이_자기_정답_키로_100점이_아니면_다시_생성한다() {
        Fake f = new Fake();
        // 모범 관찰 기록에서 정답 장소(데이룸)를 빼 R2 감점 → 거부
        f.contents.add(caseJson("테스트약A", "3").replace("\"narrative\":\"데이룸에서", "\"narrative\":\"복도에서"));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(2, f.calls);
        assertTrue(f.prompts.get(1).contains("100점이어야 함"), f.prompts.get(1));
        // 빠진 핵심 사실의 정답 키 동의어를 알려 준다
        assertTrue(f.prompts.get(1).contains("고치는 법") && f.prompts.get(1).contains("장소=데이룸"), f.prompts.get(1));
        // 구조화된 모범 기록이 없어도 거부
        Fake g = new Fake();
        g.contents.add(caseJson("테스트약A", "3").replaceAll(",\\s*\"observationRecord\"[\\s\\S]*\\}\\}\\s*$", "}}"));
        CaseGenerator.Result r2 = generator(ON, g, ALLOWED, 1).generate();
        assertFalse(r2.generated());
        assertTrue(r2.problems().stream().anyMatch(x -> x.contains("구조화된 모범 기록")), r2.problems().toString());
    }

    @Test
    void 학생이_한글로_쓴_모범_문장으로도_100점이다() {
        Fake f = new Fake();
        f.contents.add(caseJson("TestDrugA", "3").replace("TestDrugA|TestDrugA", "TestDrugA|테스트약A"));
        PatientCase c = generator(ON, f, ALLOWED_EN, 1).generate().patientCase();
        assertTrue(c.id().startsWith("GEN-"), "생성 실패: " + c.id());
        // 약명·경로를 한글로 쓴 학생 기록
        var obs = new app.domain.ObservationEntry("08:00", app.domain.Shift.DAY, List.of("불안 급증"),
                "데이룸에서 왔다 갔다 하며 \"무서워요\"라고 말함. 08:00 테스트약A 3 mg 경구로 투여함. 08:30 재평가하기로 함.",
                "조용한 곳에서 1:1로 이야기함", null);
        var med = new app.domain.MedicationRecord("O1", "테스트약A", "3", "mg", "경구", "08:00",
                app.domain.MedicationResult.GIVEN, "정규 투약", "정규 처방", true, "08:30 재평가");
        // SBAR 요소(D38 이후 PC-01 수준): S 사건·투약 약명, B 진단·입원 일수·정규 처방, A 재평가 수치, R 다음 투약 시각·관찰
        int day = c.patient().hospitalDay();
        var sbar = new app.domain.SbarReport("08:00 불안해하며 서성여 테스트약A 3mg 경구 투여함",
                "35세, 합성 진단으로 입원 " + day + "일째. 현재 처방 테스트약A", "08:30 재평가 VAS 2, 안정됨",
                List.of(new app.domain.SbarRecommendation("16:00", "테스트약A 정규 투약"),
                        new app.domain.SbarRecommendation("16:30", "불안 다시 오는지 관찰")));
        app.scoring.Scorer.Result r = app.scoring.Scorer.evaluate(c, List.of(obs), List.of(med), sbar);
        assertEquals(100.0, r.score(), r.checks().stream().filter(x -> x.status() != app.domain.CheckStatus.PASS
                && x.status() != app.domain.CheckStatus.FEEDBACK).toList().toString());
    }

    @Test
    void 영어로만_쓴_정답_키는_거부한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("TestDrugA", "3")); // 약명 동의어가 TestDrugA|TestDrugA → 한글 없음
        CaseGenerator.Result r = generator(ON, f, ALLOWED_EN, 1).generate();
        assertFalse(r.generated());
        assertTrue(r.problems().stream().anyMatch(x -> x.contains("한글·영어 약명")), r.problems().toString());
    }

    /** 영어 이름이 기본이고 한글 별칭이 있는 합성 허용 목록 */
    private static final AllowedDrugs ALLOWED_EN = AllowedDrugs.parse("""
            {"drugs":[{"name":"TestDrugA","aliases":["테스트약A"],"unit":"mg","route":"PO","minDailyDose":1,"maxDailyDose":5}]}
            """, "test");

    @Test
    void 모범_기록의_시각이_HH_mm이_아니면_다시_생성한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("{\"time\":\"16:00\",\"intervention\"", "{\"time\":\"EVENING\",\"intervention\""));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(2, f.calls);
        assertTrue(f.prompts.get(1).contains("recommendations[0].time 형식 오류"), f.prompts.get(1));
    }

    @Test
    void 연달아_만들면_장소와_성씨를_바꾸고_최근_이름과_장소는_다시_요청한다() {
        CaseGenerator g = new CaseGenerator(new AiClient(ON, new Fake()), new CaseValidator(ALLOWED),
                new CaseLoader(CaseGeneratorTest.class.getClassLoader()), 3, new java.util.Random(7));
        java.util.List<String> places = new java.util.ArrayList<>(), surnames = new java.util.ArrayList<>();
        for (int i = 0; i < 3; i++) {
            String c = g.conditions();
            var m = java.util.regex.Pattern.compile("성씨 (\\S+), 사건 장소 ([^,]+), 사건 시각 (\\d\\d:\\d\\d)").matcher(c);
            assertTrue(m.find(), c);
            surnames.add(m.group(1));
            places.add(m.group(2));
        }
        assertEquals(3, new java.util.HashSet<>(places).size(), places.toString());
        assertEquals(3, new java.util.HashSet<>(surnames).size(), surnames.toString());
        String c4 = g.conditions();
        assertTrue(c4.matches("(?s).*병실 [2-7]0[1-8]호, 진단 (" + String.join("|", CaseGenerator.DIAGNOSES) + ")\\..*"), c4);

        // 같은 생성기로 같은 이름·장소가 다시 오면 거부하고 다시 요청한다
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator g2 = generator(ON, f, ALLOWED, 3);
        assertTrue(g2.generate().generated());
        f.contents.add(caseJson("테스트약A", "3")); // 같은 이름(가상환자)·장소(데이룸)
        f.contents.add(caseJson("테스트약A", "3").replace("가상환자", "다른환자").replace("합성-1호", "합성-2호").replace("장소=데이룸", "장소=복도|데이룸")
                .replace("08:00 데이룸에서", "08:00 복도에서").replace("\"narrative\":\"데이룸에서", "\"narrative\":\"복도에서")
                // 환자 말도 바꾼다 (같은 말이면 반복 검사에 걸림, D41)
                .replace("무서워", "두려워").replace("여기… 여기 있어도 돼요?", "저기… 저기 나가도 돼요?"));
        CaseGenerator.Result r = g2.generate();
        assertTrue(r.generated(), r.problems().toString());
        String retry = f.prompts.get(f.prompts.size() - 1);
        assertTrue(retry.contains("최근에 만든 환자와 같음") && retry.contains("최근 케이스와 같음"), retry);
        assertTrue(retry.contains("최근에 만든 이름은 쓰지 않는다: 가상환자"), retry);
        assertTrue(retry.contains("patient.room이 최근 케이스와 같음"), retry);
    }

    @Test
    void 모범_기록에_정답_키_기호가_있으면_다시_생성한다() {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("08:00 테스트약A 3mg 경구 투여함", "08:00 테스트약A|TestDrugA&3mg 경구 투여함"));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertEquals(2, f.calls);
        assertTrue(f.prompts.get(1).contains("narrative에 정답 키 기호"), f.prompts.get(1));
    }

    // ---- D40: 내가 만든 AI 환자 저장·다시 열기 ----

    private static HomeController savingHome(AppState state, Fake f, app.storage.GeneratedCaseStore store, String[] who, int max) {
        return new HomeController(state, new CaseLoader(CaseGeneratorTest.class.getClassLoader()),
                generator(ON, f, ALLOWED, max), store, () -> who[0]);
    }

    @Test
    void AI_환자는_저장되어_메인으로_가도_목록에서_다시_연다(@TempDir Path dir) {
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        AppState state = new AppState();
        state.login("학생1");
        String[] who = {"student1"};
        HomeController home = savingHome(state, f, store, who, 3);
        home.setClock(() -> java.time.LocalDateTime.of(2026, 11, 30, 10, 5));
        assertNull(home.startGeneratedPractice());
        PatientCase made = state.currentCase();
        assertEquals(CaseSource.AI_GENERATED, made.source());
        // 파일 위치: generated/<로그인ID>/<케이스ID>.json
        assertTrue(Files.isRegularFile(dir.resolve("generated/student1/" + made.id() + ".json")));
        assertTrue(state.savedCaseInPractice());

        // 기록 없이 개인 메인으로 가면 사라지지만 안내가 나온다
        assertTrue(state.go(Screen.HOME));
        assertNull(state.currentCase());
        assertEquals(AppState.SAVED_CASE_NOTICE, home.takeHomeNotice());
        assertNull(home.takeHomeNotice()); // 한 번만

        // 목록에서 다시 열면 같은 환자로 새 실습
        var list = home.savedCases();
        assertEquals(1, list.size());
        assertEquals(made.id(), list.get(0).caseId());
        assertEquals(made.patient().name(), list.get(0).patientName());
        assertTrue(HomeController.savedLine(list.get(0)).endsWith(made.id() + " · 2026-11-30 10:05 만듦"), HomeController.savedLine(list.get(0)));
        assertNull(home.startSaved(made.id()));
        assertEquals(Screen.PATIENT, state.current());
        assertEquals(made, state.currentCase());
        assertTrue(state.studentObservations().isEmpty());
        assertTrue(state.notices().contains(AppState.AI_NOTICE));
    }

    @Test
    void 생성에_실패해_PC01로_돌아가면_저장하지_않는다(@TempDir Path dir) {
        Fake f = new Fake();
        f.contents.add("망가진 응답");
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        AppState state = new AppState();
        state.login("학생1");
        HomeController home = savingHome(state, f, store, new String[] {"student1"}, 2);
        assertNotNull(home.startGeneratedPractice());
        assertEquals("PC-01", state.currentCase().id());
        assertTrue(home.savedCases().isEmpty());
        assertFalse(state.savedCaseInPractice());
        assertTrue(state.go(Screen.HOME));
        assertNull(home.takeHomeNotice()); // 기본 케이스는 안내 없음
        // 기본 케이스는 저장소가 받지도 않는다
        assertFalse(store.save("student1", new CaseLoader().load("PC-01"), java.time.LocalDateTime.now()));
    }

    @Test
    void 만든_AI_환자는_만든_사용자에게만_보인다(@TempDir Path dir) {
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        String[] who = {"student1"};
        AppState state = new AppState();
        state.login("학생1");
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        HomeController home = savingHome(state, f, store, who, 3);
        assertNull(home.startGeneratedPractice());
        String id1 = state.currentCase().id();
        state.go(Screen.HOME);
        state.logout();

        who[0] = "student2";
        state.login("학생2");
        assertTrue(home.savedCases().isEmpty());
        assertNotNull(home.startSaved(id1)); // 남의 환자는 아이디를 알아도 못 연다
        assertEquals(Screen.HOME, state.current());

        who[0] = "student1";
        assertEquals(List.of(id1), home.savedCases().stream().map(app.storage.GeneratedCaseStore.Saved::caseId).toList());
        // 로그인 전이면 빈 목록
        who[0] = null;
        assertTrue(home.savedCases().isEmpty());
    }

    @Test
    void 지우면_파일만_없어지고_제출한_기록은_남는다(@TempDir Path dir) {
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        String[] who = {"student1"};
        AppState state = new AppState();
        state.login("학생1");
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        HomeController home = savingHome(state, f, store, who, 3);
        assertNull(home.startGeneratedPractice());
        PatientCase made = state.currentCase();
        // 이 환자로 제출한 기록 (원문을 따로 갖고 있다)
        InMemoryAttemptRepository repo = new InMemoryAttemptRepository();
        Attempt saved = repo.save(new Attempt(null, 1L, made.id(), made.source(), DomainJson.toJson(made),
                java.time.LocalDateTime.now(), null, null, null, null, null, null, null));
        state.go(Screen.HOME);

        var s = home.savedCases().get(0);
        assertTrue(HomeController.deleteConfirmText(s).contains("이미 제출한 실습 기록은 그대로"));
        assertTrue(home.deleteSaved(made.id()));
        assertTrue(home.savedCases().isEmpty());
        assertFalse(home.deleteSaved(made.id()));
        assertNotNull(home.startSaved(made.id()));
        assertEquals(made, CaseGenerator.restore(repo.findById(1L, saved.attemptId()).orElseThrow()));
    }

    @Test
    void 목록은_최근_것이_위이고_이상한_아이디는_거부한다(@TempDir Path dir) {
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        Fake f = new Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        PatientCase c = generator(ON, f, ALLOWED, 3).generate().patientCase();
        PatientCase older = DomainJson.fromJson(DomainJson.toJson(c).replace(c.id(), "GEN-20260101-0000"), PatientCase.class);
        assertTrue(store.save("student1", older, java.time.LocalDateTime.of(2026, 1, 1, 0, 0)));
        assertTrue(store.save("student1", c, java.time.LocalDateTime.of(2026, 11, 30, 9, 0)));
        assertEquals(List.of(c.id(), "GEN-20260101-0000"),
                store.list("student1").stream().map(app.storage.GeneratedCaseStore.Saved::caseId).toList());
        assertFalse(store.save("../x", c, java.time.LocalDateTime.now()));
        assertTrue(store.list("../student1").isEmpty());
        assertFalse(store.delete("student1", "../student1/" + c.id()));
    }
}
