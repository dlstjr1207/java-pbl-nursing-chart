package app.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.cases.CaseLoader;
import app.domain.PatientCase;
import app.ui.ObservationController.ChartPoint;
import app.ui.ObservationController.Metric;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.awt.event.MouseEvent;
import java.util.List;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;

/** 데모데이(12/07) 화면 피드백: 관찰 화면 메모·입력 나란히, 그래프 값 글자와 툴팁 */
class DemoFeedbackUiTest {

    private static final PatientCase PC01 = new CaseLoader().load("PC-01");

    @Test
    void 관찰_화면은_메모를_왼쪽_입력을_오른쪽에_나란히_두고_그래프는_위에_있다() throws Exception {
        AppState state = new AppState();
        state.login("테스터");
        state.startPractice(PC01);
        ObservationPanel panel = new ObservationPanel(state, s -> { });
        // 노트북 창(1456x819)에서 왼쪽 메뉴를 뺀 너비쯤
        panel.setSize(1200, panel.getPreferredSize().height);
        layoutAll(panel);
        Component memo = find(panel, "rawNotesScroll");
        Component input = (Component) field(panel, "inputColumn");
        Component chart = (Component) field(panel, "chart");
        Rectangle m = SwingUtilities.convertRectangle(memo.getParent(), memo.getBounds(), panel);
        Rectangle in = SwingUtilities.convertRectangle(input.getParent(), input.getBounds(), panel);
        Rectangle ch = SwingUtilities.convertRectangle(chart.getParent(), chart.getBounds(), panel);
        assertTrue(m.x + m.width <= in.x, m + " / " + in);
        assertTrue(m.y < in.y + in.height && in.y < m.y + m.height, "같은 줄: " + m + " / " + in);
        assertTrue(ch.y + ch.height <= Math.min(m.y, in.y), "그래프가 위: " + ch + " / " + m);
        // 메모가 길어도 메모 칸은 입력 열보다 길어지지 않는다 (안에서 스크롤)
        assertTrue(m.height <= in.height, m + " / " + in);
        // 메모를 아주 길게 해도 입력 열 높이와 위치는 그대로다
        int inHeight = in.height, inY = in.y;
        ((javax.swing.JTextArea) find(panel, "rawNotes")).setText("09:00 긴 메모 줄\n".repeat(200));
        panel.setSize(1200, panel.getPreferredSize().height);
        layoutAll(panel);
        Rectangle m2 = SwingUtilities.convertRectangle(memo.getParent(), memo.getBounds(), panel);
        Rectangle in2 = SwingUtilities.convertRectangle(input.getParent(), input.getBounds(), panel);
        assertEquals(inHeight, in2.height);
        assertEquals(inY, in2.y);
        assertTrue(m2.height <= in2.height, m2 + " / " + in2);
    }

    @Test
    void 그래프_점에_마우스를_올리면_시각_항목_값_단위_출처가_툴팁으로_나온다() {
        VitalChartPanel chart = new VitalChartPanel();
        chart.setSize(420, 220);
        chart.setData(Metric.PULSE.label(), Metric.PULSE.unit(),
                List.of(new ChartPoint("10:00", 88, true), new ChartPoint("10:30", 76, false)), 40, 140, 20);
        int[][] pos = chart.pointPositions();
        assertEquals("10:00 · 맥박 · 88회/분 · 기존 기록", chart.tooltipAt(pos[0][0], pos[1][0]));
        assertEquals("10:30 · 맥박 · 76회/분 · 학생 기록", chart.tooltipAt(pos[0][1] + 3, pos[1][1] - 3));
        assertNull(chart.tooltipAt(pos[0][0] + 40, pos[1][0] + 40));
        // ToolTipManager가 묻는 getToolTipText(MouseEvent): 점 위면 글, 점 밖이면 null
        MouseEvent onPoint = new MouseEvent(chart, MouseEvent.MOUSE_MOVED, 0, 0, pos[0][1], pos[1][1], 0, false);
        MouseEvent offPoint = new MouseEvent(chart, MouseEvent.MOUSE_MOVED, 0, 0, pos[0][0] + 40, pos[1][0] + 40, 0, false);
        assertEquals("10:30 · 맥박 · 76회/분 · 학생 기록", chart.getToolTipText(onPoint));
        assertEquals(new java.awt.Point(pos[0][1] + 10, pos[1][1] + 10), chart.getToolTipLocation(onPoint));
        assertNull(chart.getToolTipText(offPoint));
        assertNull(chart.getToolTipLocation(offPoint));
        // 점 밖으로 나갔다 들어와도, 데이터를 바꿔도 ToolTipManager 등록이 풀리지 않는다
        chart.mouseMoved(onPoint);
        chart.mouseMoved(offPoint);
        chart.mouseExited(new MouseEvent(chart, MouseEvent.MOUSE_EXITED, 0, 0, -1, -1, 0, false));
        assertTrue(List.of(chart.getMouseListeners()).contains(javax.swing.ToolTipManager.sharedInstance()));
        assertEquals("℃", Metric.TEMPERATURE.unit());
        chart.setData(Metric.TEMPERATURE.label(), Metric.TEMPERATURE.unit(), List.of(new ChartPoint("09:00", 36.8, true)), 35, 40, 1);
        int[][] p2 = chart.pointPositions();
        assertEquals("09:00 · 체온 · 36.8℃ · 기존 기록", chart.tooltipAt(p2[0][0], p2[1][0]));
        assertTrue(List.of(chart.getMouseListeners()).contains(javax.swing.ToolTipManager.sharedInstance()));
    }

    @Test
    void 값_글자는_점_위에_두고_이웃_글자와_겹치면_아래로_비킨다() {
        VitalChartPanel chart = new VitalChartPanel();
        chart.setSize(140, 220); // 점 간격이 좁아 위 글자끼리 겹치는 경우
        chart.setData("수축기 혈압", "mmHg",
                List.of(new ChartPoint("10:00", 120, true), new ChartPoint("10:30", 121, true), new ChartPoint("11:00", 119, false)),
                60, 180, 20);
        List<Rectangle> r = chart.valueLabelBounds();
        int[][] pos = chart.pointPositions();
        assertEquals(3, r.size());
        for (int i = 0; i < r.size(); i++) {
            for (int j = i + 1; j < r.size(); j++) assertTrue(!r.get(i).intersects(r.get(j)), i + "," + j + " " + r);
        }
        assertTrue(r.get(0).y + r.get(0).height <= pos[1][0], "첫 글자는 점 위");
        assertTrue(r.get(1).y >= pos[1][1], "겹치는 둘째 글자는 점 아래");
        assertNotNull(chart.tooltipAt(pos[0][2], pos[1][2]));
    }

    private static void layoutAll(Component c) {
        if (c instanceof Container k) {
            k.doLayout();
            for (Component x : k.getComponents()) layoutAll(x);
        }
    }

    private static Component find(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (name.equals(c.getName())) return c;
            if (c instanceof Container k) {
                Component f = find(k, name);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }
}
