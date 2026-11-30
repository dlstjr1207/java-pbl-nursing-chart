package app.ai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.domain.AiFeedback;
import java.util.List;
import org.junit.jupiter.api.Test;

/** D41: AI 글의 LaTeX·마크다운 정리. 환자 말 인용(큰따옴표 안)은 그대로 둔다. */
class AiTextTest {

    @Test
    void LaTeX_화살표와_기호를_글자로_바꾸고_남은_달러표시를_뗀다() {
        assertEquals("VAS 8 → 2로 감소", AiText.clean("VAS 8 $\\rightarrow$ 2로 감소"));
        assertEquals("불안 → 안정", AiText.clean("불안 \\to 안정"));
        assertEquals("← 이전", AiText.clean("\\leftarrow 이전"));
        assertEquals("3 × 1일", AiText.clean("3 $\\times$ 1일"));
        assertEquals("≤ 30분, ≥ 20분, ≈ 1시간", AiText.clean("$\\le$ 30분, $\\ge$ 20분, $\\approx$ 1시간"));
        assertEquals("x 값", AiText.clean("$x$ 값"));
        // \left 같은 다른 명령은 \le로 잘못 바꾸지 않는다
        assertEquals("\\left(", AiText.clean("\\left("));
        // JSON에서 역슬래시를 이스케이프하지 않아 탭·줄바꿈 글자로 읽힌 경우
        assertEquals("8 → 2", AiText.clean("8 $\to$ 2"));
        assertEquals("8 → 2", AiText.clean("8 $\rightarrow$ 2"));
    }

    @Test
    void 마크다운_표시를_뗀다() {
        assertEquals("강조된 말", AiText.clean("**강조**된 말"));
        assertEquals("기울임 글", AiText.clean("*기울임* 글"));
        assertEquals("제목\n본문", AiText.clean("## 제목\n본문"));
        assertEquals("코드 표시", AiText.clean("`코드` 표시"));
        assertEquals("3*2", AiText.clean("3*2")); // 낱말 사이의 별표 하나는 그대로
    }

    @Test
    void 큰따옴표_안_환자_말은_건드리지_않는다() {
        String t = "환자가 \"**나는** $\\to$ 괜찮아요\"라고 말함. **관찰** 필요";
        assertEquals("환자가 \"**나는** $\\to$ 괜찮아요\"라고 말함. 관찰 필요", AiText.clean(t));
        assertEquals("“*별* 보여요” → 관찰", AiText.clean("“*별* 보여요” $\\rightarrow$ 관찰"));
    }

    @Test
    void 가짜_해설이_깨끗하게_보인다() throws Exception {
        String content = "{\"strengths\":[\"재평가 수치 VAS 8 $\\\\rightarrow$ 2를 적음\"],"
                + "\"improvements\":[\"**판단 표현** 대신 관찰한 행동을 쓰세요\",\"불안 \\\\to 안정 변화를 SBAR A에\"],"
                + "\"example_rewrite\":\"## 예시\\n10:00 재평가 $\\\\rightarrow$ 차분해짐\"}";
        AiFeedback f = AiClient.parseFeedback(content);
        String shown = app.ui.ResultView.aiText(f);
        assertTrue(shown.contains("VAS 8 → 2를 적음"), shown);
        assertTrue(shown.contains("판단 표현 대신"), shown);
        assertTrue(shown.contains("불안 → 안정 변화"), shown);
        assertTrue(shown.contains("10:00 재평가 → 차분해짐"), shown);
        for (String bad : List.of("$", "\\rightarrow", "\\to", "**", "##")) assertFalse(shown.contains(bad), bad + " / " + shown);
        // 저장된 원문은 그대로다 (보일 때만 정리)
        assertTrue(f.strengths().get(0).contains("$\\rightarrow$"));
    }

    @Test
    void 예전_기록의_해설도_다시_열면_정리된_글로_보인다() {
        AiFeedback old = new AiFeedback(AiClient.STATUS_SUCCESS, List.of("**잘함** $\\rightarrow$ 유지"), List.of(), "`예시`");
        String shown = app.ui.ResultView.aiText(old);
        assertTrue(shown.contains("+ 잘함 → 유지"), shown);
        assertTrue(shown.contains("예시: 예시"), shown);
        assertEquals("**잘함** $\\rightarrow$ 유지", old.strengths().get(0));
    }

    @Test
    void 해설_지시에_일반_글과_화살표_문자를_요구한다() throws Exception {
        String[] sent = new String[1];
        AiClient ai = new AiClient(new AiConfig("t", "k", "m", "http://fake.local/v1"), (u, k, b) -> {
            sent[0] = b;
            return "{\"choices\":[{\"message\":{\"content\":\"{\\\"strengths\\\":[],\\\"improvements\\\":[],\\\"example_rewrite\\\":\\\"x\\\"}\"}}]}";
        });
        ai.explain("요약");
        assertTrue(sent[0].contains("LaTeX, 마크다운"), sent[0]);
        assertTrue(sent[0].contains("화살표는 → 문자"), sent[0]);
    }

    @Test
    void AI_케이스_글도_정리하고_예전_AI_케이스는_다시_열_때만_정리한다() {
        var c = new app.cases.CaseLoader().load("PC-01");
        String json = app.domain.DomainJson.toJson(c).replace("\"title\": \"", "\"title\": \"**굵게** ");
        var a = new app.domain.Attempt(1L, 1L, "GEN-1", app.domain.CaseSource.AI_GENERATED, json, java.time.LocalDateTime.now(),
                null, List.of(), List.of(), null, List.of(), null, null, null);
        var shownCase = app.ui.ResultView.caseOf(a);
        assertTrue(shownCase.title().startsWith("굵게 "), shownCase.title());
        assertTrue(a.generatedCaseJson().contains("**굵게**")); // 저장된 원문은 그대로
    }
}
