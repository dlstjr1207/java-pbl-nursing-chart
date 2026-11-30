package app.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.ai.AiClient;
import app.ai.AiConfig;
import app.cases.AllowedDrugs;
import app.cases.CaseGenerator;
import app.cases.CaseLoader;
import app.cases.CaseValidator;
import app.domain.DomainJson;
import app.domain.PatientCase;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 저장된 AI 환자 실습에서 메인으로 돌아올 때 안내와 'AI 환자 준비 중'이 서로 다른 줄에 함께 보인다 (v0.1.6 Windows 확인). */
class HomeNoticeTest {

    @Test
    void 돌아옴_안내와_준비_중이_따로_보이고_안내는_맨_위_메시지_줄이다(@TempDir Path dir) throws Exception {
        var store = new app.storage.GeneratedCaseStore(dir.resolve("generated"));
        AppState state = new AppState();
        state.login("학생1");
        // AI가 켜져 있는 생성기 (응답은 오지 않음: 미리 만들기는 작업 목록에만 쌓는다)
        CaseGenerator gen = new CaseGenerator(new AiClient(new AiConfig("t", "k", "m", "http://fake.local/v1"), (u, k, b) -> ""),
                new CaseValidator(AllowedDrugs.load()), new CaseLoader(), 1);
        HomeController hc = new HomeController(state, new CaseLoader(), gen, store, () -> "student1");
        List<Runnable> jobs = new ArrayList<>();
        hc.setBackground(jobs::add);
        // 저장된 AI 환자로 실습 중
        PatientCase c = DomainJson.fromJson(DomainJson.toJson(new CaseLoader().load("PC-01")).replace("\"source\": \"FIXED\"", "\"source\": \"AI_GENERATED\""), PatientCase.class);
        state.startPractice(c, true);
        HomePanel[] panel = new HomePanel[1];
        SwingUtilities.invokeAndWait(() -> panel[0] = new HomePanel(hc, () -> { }));
        assertTrue(state.go(Screen.HOME));
        SwingUtilities.invokeAndWait(() -> panel[0].reload());
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(AppState.SAVED_CASE_NOTICE, panel[0].messageText());
            assertEquals(HomeController.PREPARING_TEXT, panel[0].preparingText());
        });
        assertEquals(1, jobs.size()); // 미리 만들기가 바로 시작됨
        // 다른 화면 갱신이 다시 와도 안내는 지워지지 않는다
        SwingUtilities.invokeAndWait(() -> panel[0].refreshAiButton());
        SwingUtilities.invokeAndWait(() -> assertEquals(AppState.SAVED_CASE_NOTICE, panel[0].messageText()));
        // 메시지 줄은 패널 맨 위(생성 버튼보다 위)에 있다
        SwingUtilities.invokeAndWait(() -> {
            panel[0].setSize(1200, 900);
            layoutAll(panel[0]);
            var msg = find(panel[0], "homeMessage");
            int msgY = SwingUtilities.convertPoint(msg.getParent(), msg.getLocation(), panel[0]).y;
            var ai = panel[0].aiButton();
            int aiY = SwingUtilities.convertPoint(ai.getParent(), ai.getLocation(), panel[0]).y;
            assertTrue(msgY < aiY, msgY + " / " + aiY);
        });
    }

    private static void layoutAll(java.awt.Container c) {
        c.doLayout();
        for (var k : c.getComponents()) if (k instanceof java.awt.Container cc) layoutAll(cc);
    }

    private static java.awt.Component find(java.awt.Container c, String name) {
        for (var k : c.getComponents()) {
            if (name.equals(k.getName())) return k;
            if (k instanceof java.awt.Container cc) {
                var f = find(cc, name);
                if (f != null) return f;
            }
        }
        return null;
    }
}
