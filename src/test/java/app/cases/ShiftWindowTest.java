package app.cases;

import static org.junit.jupiter.api.Assertions.*;

import app.domain.DomainJson;
import app.domain.PatientCase;
import app.domain.SbarRecommendation;
import app.domain.SbarReport;
import app.domain.Shift;
import app.ui.ResultView;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** D40 (B): 근무 시간 밖 사건 거부, R 행 시각 기준, R 행 시각 중복 제거. */
class ShiftWindowTest {

    private static final AllowedDrugs ALLOWED = AllowedDrugs.load();

    /** 시연 AI 환자 GEN-20261127-0224 원문 (Evening 근무인데 사건이 14:27~14:40) */
    private static String gen0224() throws Exception {
        try (var in = ShiftWindowTest.class.getClassLoader().getResourceAsStream("cases/GEN-0224-shape.json")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static List<String> problems(String json) {
        return new CaseValidator(ALLOWED).check(DomainJson.fromJson(json, PatientCase.class));
    }

    private static String shiftProblem(List<String> p) {
        return p.stream().filter(x -> x.startsWith("근무 시간 밖 사건")).findFirst().orElse(null);
    }

    @Test
    void 시연_AI_환자처럼_근무_전_사건은_거부하고_고치는_법을_준다() throws Exception {
        List<String> p = problems(gen0224());
        String s = shiftProblem(p);
        assertNotNull(s, p.toString());
        assertTrue(s.contains("task는 Evening 근무(15:00~23:30)"), s);
        for (String t : List.of("메모 14:10(인계)", "메모 14:27(사건 관찰)", "메모 14:30(환자 말)", "메모 14:40(PRN 투약)",
                "관찰 로그 14:27", "모범 관찰 시각 14:35", "PRN 투약 시각 14:40")) {
            assertTrue(s.contains(t), t + " / " + s);
        }
        assertTrue(s.contains("고치는 법: Evening 근무면 사건·메모 시각을 15:00~23:30 안으로"), s);
        // 근무 안의 메모(15:10 재평가, 15:15 다음 근무 전달)는 문제로 들지 않는다
        assertFalse(s.contains("15:10") || s.contains("15:15"), s);
        // R 18:30은 근무 안의 남은 정규 투약(리튬 18:30), 23:30은 근무 끝이라 통과
        assertTrue(p.stream().noneMatch(x -> x.startsWith("SBAR R 행 시각")), p.toString());
    }

    @Test
    void 사건을_근무_안으로_옮기면_근무_시간_문제가_없다() throws Exception {
        String moved = gen0224();
        // 14시대 시각을 16시대로 (사건 흐름 순서는 그대로)
        moved = moved.replace("\"14:", "\"16:").replace("14:40 ", "16:40 ").replace("14:27", "16:27");
        List<String> p = problems(moved);
        assertNull(shiftProblem(p), p.toString());
    }

    @Test
    void 모범_관찰의_근무가_task와_다르면_거부한다() throws Exception {
        String wrong = gen0224().replace("\"shift\": \"EVENING\"", "\"shift\": \"DAY\"");
        assertTrue(problems(wrong).stream().anyMatch(x -> x.startsWith("모범 관찰 기록의 근무(DAY)가 task의 근무(Evening")),
                problems(wrong).toString());
    }

    @Test
    void R_행이_근무_중_지난_시각이거나_정규_투약이_아니면_거부한다() throws Exception {
        String base = gen0224().replace("\"14:", "\"16:").replace("14:40 ", "16:40 ").replace("14:27", "16:27");
        // 20:00 관찰: Evening 근무 안이고 정규 투약 시각이 아니다 → 거부
        String r = base.replace("\"time\": \"23:30\"", "\"time\": \"20:00\"");
        assertTrue(problems(r).stream().anyMatch(x -> x.startsWith("SBAR R 행 시각 20:00") && x.contains("근무 끝(23:30) 이후")),
                problems(r).toString());
        // 다음 날 08:30 정규 투약: Evening 근무 밖(근무 끝 이후)이므로 통과
        String next = base.replace("\"time\": \"23:30\"", "\"time\": \"08:30\"");
        assertTrue(problems(next).stream().noneMatch(x -> x.startsWith("SBAR R 행 시각")), problems(next).toString());
    }

    @Test
    void 근무_이름을_읽고_Night는_자정을_넘는다() {
        assertEquals(Shift.EVENING, CaseValidator.taskShift("2026-04-06 Evening 근무(15:00~23:30). …"));
        assertEquals(Shift.DAY, CaseValidator.taskShift("2026-10-17 Day 근무"));
        assertEquals(Shift.NIGHT, CaseValidator.taskShift("2026-05-01 night 근무"));
        assertEquals(Shift.NIGHT, CaseValidator.taskShift("2026-05-01 밤 근무"));
        assertNull(CaseValidator.taskShift("2026-05-01 근무"));
        assertTrue(CaseValidator.inShift(Shift.NIGHT, "00:30"));
        assertTrue(CaseValidator.inShift(Shift.NIGHT, "07:30"));
        assertFalse(CaseValidator.inShift(Shift.NIGHT, "22:00"));
        assertFalse(CaseValidator.inShift(Shift.EVENING, "14:59"));
        assertEquals("Night 근무(23:00~07:30)", CaseValidator.shiftLabel(Shift.NIGHT));
    }

    @Test
    void PC01은_근무_시간_검사를_통과한다() {
        PatientCase pc = new CaseLoader().load("PC-01");
        List<String> p = new CaseValidator(ALLOWED).check(pc);
        assertNull(shiftProblem(p), p.toString());
        assertTrue(p.stream().noneMatch(x -> x.startsWith("SBAR R 행 시각") || x.startsWith("모범 관찰 기록의 근무")), p.toString());
    }

    @Test
    void R_행_중재_글_앞의_같은_시각은_뗀다() {
        assertEquals("탄산리튬 투약 확인 바랍니다.", SbarRecommendation.withoutLeadingTime("18:30", "18:30 탄산리튬 투약 확인 바랍니다."));
        assertEquals("탄산리튬 투약", SbarRecommendation.withoutLeadingTime("18:30", "18:30에 탄산리튬 투약"));
        assertEquals("탄산리튬 투약", SbarRecommendation.withoutLeadingTime("18:30", "18:30, 탄산리튬 투약"));
        // 다른 시각이면 내용이므로 그대로
        assertEquals("16:00 관찰 후 18:30 투약", SbarRecommendation.withoutLeadingTime("18:30", "16:00 관찰 후 18:30 투약"));
        assertEquals("18:30", SbarRecommendation.withoutLeadingTime("18:30", "18:30"));
        // 생성 응답을 읽을 때 정리한다
        var root = GeneratedCaseJson.normalize("{\"modelAnswer\":{\"sbarReport\":{\"recommendations\":"
                + "[{\"time\":\"18:30\",\"intervention\":\"18:30 탄산리튬 투약 확인 바랍니다.\"}]}}}");
        assertEquals("탄산리튬 투약 확인 바랍니다.", root.getAsJsonObject("modelAnswer").getAsJsonObject("sbarReport")
                .getAsJsonArray("recommendations").get(0).getAsJsonObject().get("intervention").getAsString());
        // 한 문단 인계 기록과 결과 R 줄에도 시각이 한 번만
        SbarReport r = new SbarReport("상황", "배경", "평가", List.of(
                new SbarRecommendation("18:30", "18:30 탄산리튬 투약 확인 바랍니다."),
                new SbarRecommendation("23:30", "환자 상태 관찰 바랍니다.")));
        String para = ResultView.handoffParagraph(r);
        assertEquals("상황. 배경. 평가. 18:30 탄산리튬 투약 확인 바랍니다, 23:30 환자 상태 관찰 바랍니다.", para);
        assertFalse(para.contains("18:30 18:30"));
    }

    @Test
    void 메모_위에_순서_안내가_항상_붙는다() throws Exception {
        String pc = app.ui.RawNotesView.text(new CaseLoader().load("PC-01"));
        String ai = app.ui.RawNotesView.text(DomainJson.fromJson(gen0224(), PatientCase.class));
        for (String t : List.of(pc, ai)) {
            assertTrue(t.contains(app.ui.RawNotesView.ORDER_NOTICE), t);
            assertTrue(t.indexOf(app.ui.RawNotesView.ORDER_NOTICE) < t.indexOf("• "), t);
        }
        assertEquals("※ 메모는 적어 둔 순서대로가 아니라 섞여 있고, 이번 일과 관계없는 메모도 있습니다.", app.ui.RawNotesView.ORDER_NOTICE);
    }

    @Test
    void 생성_지시에_근무_시간과_R_시각_규칙이_있다() {
        var g = new CaseGenerator(new app.ai.AiClient(app.ai.AiConfig.disabled(), (u, k, b) -> ""), new CaseValidator(ALLOWED),
                new CaseLoader(), 1);
        String sys = g.systemPrompt();
        assertTrue(sys.contains("Evening 근무면 사건을 15:00~23:30 안으로"), sys);
        assertTrue(sys.contains("recommendations의 time은 다음 근무에 할 일이므로 근무 끝 이후 시각"), sys);
        assertTrue(sys.contains("intervention 글에는 시각을 다시 쓰지 않는다"), sys);
    }
}
