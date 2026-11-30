package app.cases;

import static app.cases.CaseGeneratorTest.ALLOWED;
import static app.cases.CaseGeneratorTest.ON;
import static app.cases.CaseGeneratorTest.caseJson;
import static app.cases.CaseGeneratorTest.generator;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.ai.AiClient;
import app.domain.DomainJson;
import app.domain.PatientCase;
import app.domain.RawNote;
import app.ui.AppState;
import app.ui.HomeController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** D41: 생성 다양성(상황 유형·반복 검사·예시 낱말)과 속도(메모 섞기·모범 문장·기록·미리 만들기). 가짜 AI만 쓴다. */
class CaseDiversityTest {

    private static CaseGenerator plain(long seed) {
        return new CaseGenerator(new AiClient(ON, new CaseGeneratorTest.Fake()), new CaseValidator(ALLOWED),
                new CaseLoader(CaseDiversityTest.class.getClassLoader()), 3, new Random(seed));
    }

    @Test
    void 지시문과_견본에_특정_증상_예시_낱말이_없다() {
        CaseGenerator g = plain(1);
        String all = g.systemPrompt() + g.userPrompt(g.conditions(), List.of(), null);
        for (String w : List.of("손톱", "서성", "감시", "답답", "무서워", "왔다 갔다")) {
            assertFalse(all.contains(w), "지시문에 증상 예시 '" + w + "'이(가) 있음");
        }
        // 환자 말 형식(말줄임표·되풀이) 안내는 남아 있다
        assertTrue(all.contains("말줄임표"));
        assertTrue(all.contains("되풀이"));
        // 글 형식 지시 (LaTeX·마크다운 금지)
        assertTrue(all.contains("LaTeX, 마크다운"));
    }

    @Test
    void 상황_유형은_데이터_파일에서_읽고_회복기는_진단이_아니라_상황이다() {
        Situations s = Situations.load();
        assertTrue(s.all().size() >= 8);
        for (String dx : CaseGenerator.DIAGNOSES) assertFalse(s.forDiagnosis(dx).isEmpty(), dx);
        assertFalse(CaseGenerator.DIAGNOSES.contains("회복기"));
        var recovery = s.all().stream().filter(Situations.Situation::recovery).toList();
        assertFalse(recovery.isEmpty());
        for (var r : recovery) assertTrue(r.diagnoses().containsAll(List.of("조현병", "조현정동장애", "양극성 장애")), r.id());
        // 사용자가 예로 든 상황이 있다
        for (String name : List.of("환청", "투약", "와해", "위축", "과다 활동", "수면 감소", "과대 사고", "다툼")) {
            assertTrue(s.all().stream().anyMatch(x -> x.name().contains(name)), name);
        }
    }

    @Test
    void 회복기_상황은_네_번에_한_번꼴로만_고른다() {
        Situations s = Situations.load();
        Random r = new Random(11);
        int recovery = 0, n = 2000;
        for (int i = 0; i < n; i++) if (s.pick("조현병", List.of(), r).orElseThrow().recovery()) recovery++;
        assertTrue(recovery > n * 0.18 && recovery < n * 0.32, String.valueOf(recovery));
    }

    @Test
    void 상황_유형이_조건에_들어가고_진단에_맞는다() {
        CaseGenerator g = plain(3);
        Situations s = Situations.load();
        for (int i = 0; i < 6; i++) {
            String c = g.conditions();
            var m = java.util.regex.Pattern.compile("진단 ([^.]+)\\.[\\s\\S]*상황 유형: ([^.(]+?)( \\(|\\.)").matcher(c);
            assertTrue(m.find(), c);
            String dx = m.group(1), name = m.group(2).trim();
            var sit = s.all().stream().filter(x -> x.name().equals(name)).findFirst().orElseThrow(() -> new AssertionError(name));
            assertTrue(sit.fits(dx), dx + " / " + name);
            assertTrue(c.contains("장면: " + sit.scene()), c);
            assertTrue(c.contains("근무: "), c);
        }
    }

    @Test
    void 같은_사용자의_최근_상황_3개는_피한다() {
        Situations s = Situations.load();
        for (long seed = 0; seed < 20; seed++) {
            CaseGenerator g = plain(seed);
            String dx = "조현병";
            List<String> fit = s.forDiagnosis(dx).stream().map(Situations.Situation::id).toList();
            List<String> recent = fit.subList(0, 3);
            var picked = s.pick(dx, recent, new Random(seed)).orElseThrow();
            assertFalse(recent.contains(picked.id()), picked.id());
            // 생성기도 사용자 기록(History)의 최근 3개를 피한다
            g.conditions(new CaseGenerator.History(List.of(), List.of()));
            String c = g.conditions(new CaseGenerator.History(s.all().stream().map(Situations.Situation::id).limit(3).toList(), List.of()));
            for (var x : s.all().subList(0, 3)) assertFalse(c.contains("상황 유형: " + x.name() + "."), c);
        }
    }

    @Test
    void 메모_순서는_프로그램이_섞는다() {
        PatientCase pc01 = new CaseLoader().load("PC-01");
        List<RawNote> sorted = pc01.rawNotes().stream().sorted(java.util.Comparator.comparing(RawNote::time)).toList();
        for (long seed = 0; seed < 10; seed++) {
            List<RawNote> t = CaseGenerator.shuffleNotes(sorted, new Random(seed));
            assertEquals(new HashSet<>(sorted), new HashSet<>(t)); // 메모 글·시각은 그대로, 순서만
            assertEquals(sorted.get(0), t.get(0)); // 첫 인계 메모는 맨 위
            assertTrue(CaseGenerator.descents(t) >= 2, t.toString());
        }
        // AI가 시각순으로 보낸 메모도 생성 결과에서는 섞여 있다
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        String json = caseJson("테스트약A", "3");
        PatientCase parsed = DomainJson.fromJson(json, PatientCase.class); // {DAY}는 가짜 AI가 채운다
        List<RawNote> inOrder = new ArrayList<>(parsed.rawNotes());
        inOrder.sort(java.util.Comparator.comparing(RawNote::time));
        f.contents.add(json.replaceFirst("(?s)\"rawNotes\":\\[.*?\\],\\s*\"answerKey\"",
                java.util.regex.Matcher.quoteReplacement("\"rawNotes\":" + new com.google.gson.Gson().toJson(inOrder) + ",\"answerKey\"")));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 1).generate();
        assertTrue(r.generated(), r.problems().toString());
        assertTrue(CaseGenerator.descents(r.patientCase().rawNotes()) >= 2);
        assertTrue(f.prompts.get(0).contains("배열은 시각 순서대로 쓴다"));
    }

    @Test
    void 모범_문장과_브리핑이_없으면_구조화된_모범_기록으로_만든다() {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("\"briefing\":\"08:00 데이룸에서 서성이며 \\\"무서워요\\\"라고 말함.\",", "")
                .replace("\"observation\":\"합성 모범\",\"medication\":\"합성 모범\",\"sbar\":\"S: 합성\",", ""));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 1).generate();
        assertTrue(r.generated(), r.problems().toString());
        var m = r.patientCase().modelAnswer();
        assertEquals(m.observationRecord().narrative() + " " + m.observationRecord().intervention(), m.observation());
        assertEquals("08:00 테스트약A 3mg PO 투여(정규 투약). 구강 확인. 08:30 재평가.", m.medication());
        assertTrue(m.sbar().startsWith("S: " + m.sbarReport().situation() + "\nB: "), m.sbar());
        assertTrue(m.sbar().endsWith("R: 16:00 테스트약A 정규 투약, 16:30 불안 재발 관찰"), m.sbar());
        assertTrue(r.patientCase().briefing().startsWith(m.observationRecord().narrative()), r.patientCase().briefing());
    }

    @Test
    void 다시_요청할_때_보내는_직전_케이스는_한_줄이고_프로그램이_만드는_칸이_없다() {
        PatientCase c = DomainJson.fromJson(caseJson("테스트약A", "3").replace("{DAY}", "10"), PatientCase.class);
        String prev = CaseGenerator.previousJson(c);
        assertFalse(prev.contains("\n"));
        assertFalse(prev.contains("\"briefing\""));
        assertFalse(prev.contains("\"observation\":"));
        assertTrue(prev.contains("\"observationRecord\""));
        assertTrue(prev.contains("\"answerKey\""));
    }

    @Test
    void 최근_케이스와_행동_낱말이나_환자_말이_많이_겹치면_거부한다() {
        PatientCase a = DomainJson.fromJson(caseJson("테스트약A", "3").replace("{DAY}", "10"), PatientCase.class);
        // 같은 환자 말 → 거부
        List<String> p = CaseValidator.repetitionProblems(a, List.of(a));
        assertTrue(p.stream().anyMatch(x -> x.startsWith("반복: 환자 말")), p.toString());
        // 행동 낱말이 겹치면 거부
        PatientCase withAct = withActs(a, "행동=서성|손떨림");
        PatientCase other = withActs(DomainJson.fromJson(caseJson("테스트약A", "3").replace("{DAY}", "10")
                .replace("무서워", "두려워").replace("여기… 여기 있어도 돼요?", "저기… 저기 나가도 돼요?"), PatientCase.class), "행동=서성|웅크림");
        assertTrue(CaseValidator.repetitionProblems(withAct, List.of(other)).stream().anyMatch(x -> x.startsWith("반복: 관찰 행동 낱말(서성)")));
        // 다른 행동·다른 말이면 통과
        PatientCase fresh = withActs(other, "행동=혼잣말|귀를 막음");
        assertEquals(List.of(), CaseValidator.repetitionProblems(fresh, List.of(withAct)));
        assertEquals(List.of(), CaseValidator.repetitionProblems(a, List.of()));
    }

    private static PatientCase withActs(PatientCase c, String act) {
        List<String> obs = new ArrayList<>(c.answerKey().observationElements());
        obs.removeIf(x -> x.startsWith("행동="));
        obs.add(act);
        var k = new app.domain.AnswerKey(obs, c.answerKey().medicationElements(), c.answerKey().sbarElements());
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), c.patient(), c.adr(),
                c.riskTier(), c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(),
                c.briefing(), c.sbarReference(), k, c.modelAnswer(), c.rawNotes(), c.task());
    }

    @Test
    void 생성_기록에는_시간_응답_길이_불합격_이유만_남고_키와_지시문은_없다() {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("\"age\":35", "\"age\":70"));
        f.contents.add(caseJson("테스트약A", "3"));
        List<String> lines = new ArrayList<>();
        CaseGenerator g = generator(ON, f, ALLOWED, 3).withLog(lines::add);
        assertTrue(g.generate().generated());
        assertEquals(4, lines.size(), lines.toString());
        assertTrue(lines.get(0).startsWith("생성 시작 | 진단 "), lines.get(0));
        assertTrue(lines.get(0).contains("| 상황 "), lines.get(0));
        assertTrue(lines.get(1).matches("시도 1/3 \\| [0-9.]+초 \\| 응답 \\d+자 \\| 불합격 \\d+건: .*patient\\.age.*"), lines.get(1));
        assertTrue(lines.get(2).matches("시도 2/3 \\| [0-9.]+초 \\| 응답 \\d+자 \\| 통과"), lines.get(2));
        assertTrue(lines.get(3).startsWith("생성 끝 | 통과 | 시도 2 | 총 "), lines.get(3));
        String all = String.join("\n", lines);
        assertFalse(all.contains("fake-key"));
        assertFalse(all.contains("너는 간호학생"));
        assertFalse(all.contains("rawNotes"));
    }

    @Test
    void 생성_기록_파일에_줄을_덧붙인다(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("logs/case-generation.log");
        GenerationLog log = GenerationLog.file(file);
        log.write("시도 1/5 | 1.0초 | 응답 10자 | 통과");
        log.write("생성 끝 | 통과");
        List<String> lines = Files.readAllLines(file);
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).endsWith("시도 1/5 | 1.0초 | 응답 10자 | 통과"));
        assertEquals("…", GenerationLog.shorten("가".repeat(200)).substring(GenerationLog.REASON_MAX));
    }

    @Test
    void 끝의_닫는_괄호가_빠지거나_따옴표를_이스케이프하지_않은_응답은_고쳐_읽는다() {
        assertEquals("{\"a\":[1,{\"b\":2}]}", GeneratedCaseJson.closeBrackets("{\"a\":[1,{\"b\":2}"));
        assertEquals("{\"t\":\"a}b\"}", GeneratedCaseJson.closeBrackets("{\"t\":\"a}b\""));
        String full = caseJson("테스트약A", "3").replace("{DAY}", "10").trim();
        var cut = GeneratedCaseJson.normalize(full.substring(0, full.length() - 1)); // 맨 끝 } 빠짐
        assertTrue(cut.has("answerKey"));
        var quotes = GeneratedCaseJson.normalize("{\"title\":\"환자가 \"집에 갈래\" 라고 함\",\"task\":\"x\"}");
        assertEquals("환자가 \"집에 갈래\" 라고 함", quotes.get("title").getAsString());
    }

    @Test
    void 정답_키_동의어의_어미만_다르면_메모의_형태로_맞추고_내용이_다르면_그대로_둔다() {
        assertEquals("차분해", CaseGenerator.ending("차분해진", "재평가차분해짐"));
        assertEquals("안정", CaseGenerator.ending("안정됨", "다소안정되어"));
        assertEquals("차분해짐", CaseGenerator.ending("차분해짐", "재평가차분해짐")); // 이미 있으면 그대로
        assertEquals("08:30 탄산리튬", CaseGenerator.ending("08:30 탄산리튬", "18:30탄산리튬")); // 내용(시각) 차이는 고치지 않음
        assertEquals("불안 급증", CaseGenerator.ending("불안 급증", "불안및초조")); // 한 글자만 떼므로 낱말을 지우지 않음
        PatientCase c = DomainJson.fromJson(caseJson("테스트약A", "3").replace("{DAY}", "10")
                .replace("\"재평가 결과=안정\"", "\"재평가 결과=안정됨|차분\""), PatientCase.class);
        PatientCase t = CaseGenerator.tidyKeyEndings(c);
        assertEquals("재평가 결과=안정|차분", t.answerKey().sbarElements().assessment().get(0));
        assertEquals(c.answerKey().observationElements(), t.answerKey().observationElements());
    }

    @Test
    void 고쳐_달라고_해도_같은_문제가_두_번_이어지면_조건을_새로_뽑아_처음부터_만든다() {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        String bad = caseJson("테스트약A", "3").replace("\"age\":35", "\"age\":70");
        f.contents.add(bad);
        f.contents.add(bad);
        f.contents.add(caseJson("테스트약A", "3"));
        List<String> lines = new ArrayList<>();
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 5).withLog(lines::add).generate();
        assertTrue(r.generated(), r.problems().toString());
        assertEquals(3, f.calls);
        assertTrue(f.prompts.get(1).contains("이전 응답:"), "두 번째는 고쳐 달라는 요청");
        assertFalse(f.prompts.get(2).contains("이전 응답:"), "세 번째는 처음부터");
        assertTrue(lines.stream().anyMatch(x -> x.startsWith("같은 문제 반복 → 조건을 새로 뽑아 처음부터")), lines.toString());
    }

    @Test
    void 조건에_R_행_시각_안내가_있고_Evening_사건은_저녁_정규_투약_전이다() {
        Random r = new Random(5);
        for (int i = 0; i < 50; i++) {
            String t = CaseGenerator.eventTime(app.domain.Shift.EVENING, false, r);
            assertTrue(t.compareTo("16:00") >= 0 && t.compareTo("17:30") <= 0, t);
            String d = CaseGenerator.eventTime(app.domain.Shift.DAY, false, r);
            assertTrue(d.compareTo("08:00") >= 0 && d.compareTo("13:00") <= 0, d);
        }
        String c = plain(9).conditions();
        assertTrue(c.contains("SBAR R 행 시각: 사건 시각("), c);
        assertTrue(c.contains("이미 지난 투약 시각은 쓰지 않는다"), c);
    }

    @Test
    void 가림_표시_이름은_다시_요청한다() {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        f.contents.add(caseJson("테스트약A", "3").replace("\"name\":\"가상환자\"", "\"name\":\"홍OO\""));
        f.contents.add(caseJson("테스트약A", "3"));
        CaseGenerator.Result r = generator(ON, f, ALLOWED, 3).generate();
        assertTrue(r.generated());
        assertTrue(f.prompts.get(1).contains("가림 표시 금지"), f.prompts.get(1));
    }

    // ---- 미리 만들기 (D41) ----

    private static HomeController home(CaseGeneratorTest.Fake f, app.storage.GeneratedCaseStore store, String[] who, List<Runnable> jobs) {
        AppState state = new AppState();
        state.login("학생1");
        HomeController h = new HomeController(state, new CaseLoader(CaseDiversityTest.class.getClassLoader()),
                generator(ON, f, ALLOWED, 3), store, () -> who[0]);
        h.setBackground(jobs::add); // 백그라운드 대신 테스트가 직접 돌린다
        return h;
    }

    @Test
    void 미리_만들기는_한_명만_만들고_시작하지_않은_환자가_있으면_더_만들지_않는다(@TempDir Path dir) {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        String[] who = {"student1"};
        List<Runnable> jobs = new ArrayList<>();
        HomeController h = home(f, store, who, jobs);
        int[] done = {0};
        assertTrue(h.startPrefetch(() -> done[0]++));
        assertTrue(h.preparing());
        assertFalse(h.startPrefetch(() -> done[0]++)); // 만드는 중이면 또 만들지 않음
        assertEquals(1, jobs.size());
        jobs.remove(0).run();
        assertEquals(1, done[0]);
        assertFalse(h.preparing());
        assertEquals(1, f.calls);
        var list = h.savedCases();
        assertEquals(1, list.size());
        assertFalse(list.get(0).started());
        assertTrue(HomeController.savedLine(list.get(0)).endsWith("· 새 환자(미리 만듦)"));
        assertNotNull(list.get(0).situationId());
        assertTrue(h.hasPrepared());
        // 시작하지 않은 환자가 있으면 다시 메인에 와도 만들지 않는다 (하루 상한 아끼기)
        assertFalse(h.startPrefetch(() -> { }));
        assertTrue(jobs.isEmpty());
        assertEquals(1, f.calls);

        // 미리 만든 환자로 시작하면 시작한 것으로 표시되고, 그 뒤에야 다음 1명을 만든다
        assertNull(h.startPrepared());
        assertTrue(h.savedCases().get(0).started());
        assertFalse(h.hasPrepared());
        assertTrue(h.startPrefetch(() -> { }));
        assertEquals(1, jobs.size());
    }

    @Test
    void 미리_만들기는_AI가_꺼져_있거나_로그인_전이면_하지_않고_실패하면_저장하지_않는다(@TempDir Path dir) {
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        List<Runnable> jobs = new ArrayList<>();
        // 로그인 전
        String[] nobody = {null};
        assertFalse(home(new CaseGeneratorTest.Fake(), store, nobody, jobs).startPrefetch(null));
        // AI 꺼짐
        HomeController off = new HomeController(new AppState(), new CaseLoader(CaseDiversityTest.class.getClassLoader()),
                new CaseGenerator(new AiClient(app.ai.AiConfig.disabled(), (u, k, b) -> ""), new CaseValidator(ALLOWED),
                        new CaseLoader(CaseDiversityTest.class.getClassLoader()), 3), store, () -> "student1");
        off.setBackground(jobs::add);
        assertFalse(off.startPrefetch(null));
        assertTrue(jobs.isEmpty());
        // 생성 실패(PC-01로 돌아감)면 저장하지 않는다
        CaseGeneratorTest.Fake bad = new CaseGeneratorTest.Fake();
        bad.fail = true;
        String[] who = {"student2"};
        HomeController h = home(bad, store, who, jobs);
        assertTrue(h.startPrefetch(null));
        jobs.remove(0).run();
        assertTrue(h.savedCases().isEmpty());
        assertFalse(h.preparing());
    }

    @Test
    void 버튼으로_만든_환자의_상황_유형을_기억해_다음_생성에서_피한다(@TempDir Path dir) {
        CaseGeneratorTest.Fake f = new CaseGeneratorTest.Fake();
        f.contents.add(caseJson("테스트약A", "3"));
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        String[] who = {"student1"};
        AppState state = new AppState();
        state.login("학생1");
        HomeController h = new HomeController(state, new CaseLoader(CaseDiversityTest.class.getClassLoader()),
                generator(ON, f, ALLOWED, 3), store, () -> who[0]);
        assertNull(h.startGeneratedPractice());
        var saved = h.savedCases().get(0);
        assertTrue(saved.started());
        assertNotNull(saved.situationId());
        var hist = h.history("student1");
        assertEquals(List.of(saved.situationId()), hist.recentSituationIds());
        assertEquals(1, hist.recentCases().size());
        // 다른 사용자의 기록은 쓰지 않는다
        assertEquals(CaseGenerator.History.EMPTY.recentSituationIds(), h.history("student2").recentSituationIds());
    }
}
