package app.ui;

import app.domain.PatientCase;
import app.domain.Shift;
import app.ui.ObservationController.Metric;
import app.ui.ObservationController.SaveResult;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;

/**
 * 활력징후·관찰 화면 (S3). 위쪽에 추이 차트와 시각순 관찰 목록, 아래쪽에 원자료 메모(왼쪽)와 입력(오른쪽: 정신상태 평가 + 관찰 입력)을
 * 나란히 둔다 (데모데이 피드백: 메모를 보면서 입력). 메모는 스크롤 칸이라 길어도 입력 칸을 밀지 않는다.
 * 검증과 저장은 ObservationController가 맡고, 이 클래스는 입력값을 모아 전달하고 결과를 보여 준다.
 */
public class ObservationPanel extends JPanel implements Reloadable {
    private final AppState state;
    private final ObservationController controller;

    /** 상황 브리핑(과제). 화면 맨 위에 큰 글씨로, 스크롤 없이 전체가 보이게 둔다 (polish 6). */
    private final JTextArea briefing = new JTextArea();
    /** 원자료 메모 카드 (제목을 케이스에 맞게 바꾼다). */
    private JPanel briefingCard;
    private final JComboBox<Metric> metricBox = new JComboBox<>(Metric.values());
    private final VitalChartPanel chart = new VitalChartPanel();
    /** 관찰 기록 목록: 한 줄씩 출처 배지 + 줄바꿈되는 글 (polish 5). */
    private final JPanel logPanel = new JPanel();

    private final JTextField timeField = new JTextField(6);
    private final Map<Shift, JRadioButton> shiftButtons = new EnumMap<>(Shift.class);
    private final ButtonGroup shiftGroup = new ButtonGroup();
    private final List<JCheckBox> tagBoxes = new ArrayList<>();
    private final JTextArea narrativeArea = new JTextArea(3, 30);
    private final JTextField interventionField = new JTextField(30);
    private final Map<Metric, JTextField> vitalFields = new EnumMap<>(Metric.class);
    private final JLabel errorLabel = new JLabel(" ");

    /** 정신상태 평가(MSE, D38): 의식 수준 5단계와 글칸 5개. 긴 글도 다 보이게 여러 줄 칸(줄바꿈)으로 둔다 (D40) */
    private final JComboBox<String> consciousnessBox = new JComboBox<>();
    private final javax.swing.JTextArea appearanceField = mseArea();
    private final javax.swing.JTextArea moodField = mseArea();
    private final javax.swing.JTextArea thoughtField = mseArea();
    private final javax.swing.JTextArea perceptionField = mseArea();
    private final javax.swing.JTextArea orientationField = mseArea();

    /** 정신상태 평가 글칸: 처음 2줄(메모 옆 입력 열이 노트북 화면 높이 안에 들게), 글이 길면 줄바꿈되며 늘어난다. Tab은 다음 칸으로 간다 */
    private static javax.swing.JTextArea mseArea() {
        javax.swing.JTextArea a = new javax.swing.JTextArea(2, 24);
        a.setLineWrap(true);
        a.setWrapStyleWord(true);
        a.setFocusTraversalKeys(java.awt.KeyboardFocusManager.FORWARD_TRAVERSAL_KEYS, null);
        a.setFocusTraversalKeys(java.awt.KeyboardFocusManager.BACKWARD_TRAVERSAL_KEYS, null);
        a.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Theme.LINE),
                BorderFactory.createEmptyBorder(4, 6, 4, 6)));
        return a;
    }
    private final JLabel mseLabel = new JLabel(" ");
    private JButton mseSave;
    /** 고르지 않음 */
    static final String NOT_CHOSEN = "선택 안 함";

    /** onNavigate: 다른 화면으로 이동하는 콜백(보통 MainFrame::show). */
    public ObservationPanel(AppState state, Consumer<Screen> onNavigate) {
        super(new BorderLayout(8, 8));
        this.state = state;
        this.controller = new ObservationController(state);
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        add(buildTop(), BorderLayout.NORTH);
        // 메모(왼쪽)와 입력(오른쪽)을 같은 너비로 나란히 (GridLayout 1행 2열)
        JPanel work = new JPanel(new GridLayout(1, 2, 12, 0));
        work.setName("memoAndInput");
        work.setOpaque(false);
        work.add(buildBriefing());
        inputColumn = new JPanel(new BorderLayout(0, 6));
        inputColumn.setOpaque(false);
        inputColumn.add(buildMentalStatus(), BorderLayout.NORTH);
        inputColumn.add(buildForm(onNavigate), BorderLayout.CENTER);
        work.add(inputColumn);
        add(work, BorderLayout.CENTER);
        metricBox.addActionListener(e -> refreshChart());
        // 차트 항목을 한글 이름으로 보여 준다 (모양만)
        metricBox.setRenderer(new javax.swing.DefaultListCellRenderer() {
            @Override
            public java.awt.Component getListCellRendererComponent(javax.swing.JList<?> l, Object v, int i, boolean s, boolean f) {
                return super.getListCellRendererComponent(l, v instanceof Metric m ? m.label() : v, i, s, f);
            }
        });
        reload();
    }

    /** 입력 열(정신상태 평가 + 관찰 입력). 메모 칸 높이를 이 열에 맞춘다 */
    private JPanel inputColumn;
    /** 원자료 메모 스크롤 칸 */
    private JScrollPane briefingScroll;

    /** 원자료 메모 카드: 글은 스크롤 칸 안에 두어, 메모가 길어도 오른쪽 입력 열의 높이를 넘지 않는다 */
    private JPanel buildBriefing() {
        JPanel card = Theme.cardPanel(RawNotesView.NOTES_TITLE, new BorderLayout());
        briefingCard = card;
        briefing.setName("rawNotes");
        RawNotesView.protect(briefing);
        briefing.setLineWrap(true);
        briefing.setWrapStyleWord(true);
        briefing.setOpaque(false);
        briefing.setFont(Theme.font(java.awt.Font.PLAIN, 15f));
        briefingScroll = new JScrollPane(briefing, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        briefingScroll.setName("rawNotesScroll");
        briefingScroll.setBorder(BorderFactory.createEmptyBorder());
        briefingScroll.setOpaque(false);
        briefingScroll.getViewport().setOpaque(false);
        briefingScroll.getVerticalScrollBar().setUnitIncrement(16);
        // 선호 높이를 작게 두어 이 행의 높이는 입력 열이 정한다 (GridLayout은 두 칸 중 큰 선호 높이를 쓴다)
        briefingScroll.setPreferredSize(new java.awt.Dimension(200, 120));
        card.add(briefingScroll, BorderLayout.CENTER);
        return card;
    }

    private JPanel buildTop() {
        JPanel top = new JPanel(new GridLayout(1, 2, 8, 8));
        JPanel left = new JPanel(new BorderLayout(4, 4));
        left.setBorder(BorderFactory.createTitledBorder("활력징후 추이 (● 기존 / ○ 학생 기록)"));
        left.add(metricBox, BorderLayout.NORTH);
        left.add(chart, BorderLayout.CENTER);

        logPanel.setLayout(new javax.swing.BoxLayout(logPanel, javax.swing.BoxLayout.Y_AXIS));
        logPanel.setOpaque(false);
        JPanel logCard = new JPanel(new BorderLayout());
        logCard.setBorder(BorderFactory.createTitledBorder("관찰 기록 (날짜·시간 | 내용 | 서명)"));
        // 기록이 많아져도 그래프 옆 높이를 넘지 않게 스크롤 칸에 둔다 (아래 메모·입력이 밀리지 않게)
        JPanel logTop = new JPanel(new BorderLayout());
        logTop.setOpaque(false);
        logTop.add(logPanel, BorderLayout.NORTH);
        Theme.WidthTrackingPanel logView = new Theme.WidthTrackingPanel(logTop);
        logView.setOpaque(false);
        JScrollPane logScroll = new JScrollPane(logView, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED, JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        logScroll.setName("logScroll");
        logScroll.setBorder(BorderFactory.createEmptyBorder());
        logScroll.setOpaque(false);
        logScroll.getViewport().setOpaque(false);
        logScroll.getVerticalScrollBar().setUnitIncrement(16);
        logScroll.setPreferredSize(new java.awt.Dimension(200, chart.getPreferredSize().height));
        logCard.add(logScroll, BorderLayout.CENTER);
        top.add(left);
        top.add(logCard);
        return top;
    }

    /** 정신상태 평가 입력 (D38). 점수에는 넣지 않고, 적지 않으면 결과에 피드백이 나온다. */
    private JPanel buildMentalStatus() {
        JPanel p = new JPanel(new BorderLayout(6, 6));
        p.setBorder(BorderFactory.createTitledBorder("정신상태 평가 (MSE · 배점 없음)"));
        consciousnessBox.addItem(NOT_CHOSEN);
        app.domain.MentalStatus.CONSCIOUSNESS.forEach(consciousnessBox::addItem);
        consciousnessBox.setName("mse-consciousness");
        JPanel r1 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        r1.add(new JLabel("의식 수준"));
        r1.add(consciousnessBox);
        p.add(r1, BorderLayout.NORTH);
        // 글칸은 두 줄 격자로: 칸마다 이름(위)과 여러 줄 입력(아래)
        JPanel grid = new JPanel(new GridLayout(0, 2, 10, 8));
        String[] names = {"외모·행동", "기분·정동", "사고 내용", "지각(환청·환시)", "지남력"};
        javax.swing.JTextArea[] f = mseFields();
        for (int i = 0; i < f.length; i++) {
            JPanel cell = new JPanel(new BorderLayout(0, 2));
            cell.setOpaque(false);
            cell.add(new JLabel(names[i]), BorderLayout.NORTH);
            cell.add(f[i], BorderLayout.CENTER);
            grid.add(cell);
        }
        p.add(grid, BorderLayout.CENTER);
        JPanel r2 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        mseSave = new JButton("정신상태 평가 저장");
        mseSave.addActionListener(e -> saveMentalStatus());
        r2.add(mseSave);
        r2.add(mseLabel);
        p.add(r2, BorderLayout.SOUTH);
        return p;
    }

    private javax.swing.JTextArea[] mseFields() {
        return new javax.swing.JTextArea[] {appearanceField, moodField, thoughtField, perceptionField, orientationField};
    }

    private void saveMentalStatus() {
        String level = (String) consciousnessBox.getSelectedItem();
        SaveResult r = controller.saveMentalStatus(NOT_CHOSEN.equals(level) ? null : level, appearanceField.getText(),
                moodField.getText(), thoughtField.getText(), perceptionField.getText(), orientationField.getText());
        mseLabel.setForeground(r.saved() ? Theme.GREEN : Theme.RED);
        mseLabel.setText(r.saved() ? "저장했습니다." : String.join(" ", r.errors().byField().values()));
    }

    /** 저장된 정신상태 평가로 칸을 채운다. 다시 보기 중에는 고칠 수 없게 한다. */
    private void showMentalStatus() {
        app.domain.MentalStatus m = state.mentalStatus();
        consciousnessBox.setSelectedItem(m == null || m.consciousness() == null ? NOT_CHOSEN : m.consciousness());
        List<String> v = m == null ? null : m.values();
        javax.swing.JTextArea[] f = mseFields();
        for (int i = 0; i < f.length; i++) {
            f[i].setText(v == null || v.get(i + 1) == null ? "" : v.get(i + 1));
            f[i].setEditable(!state.isReviewing());
            f[i].setCaretPosition(0);
        }
        consciousnessBox.setEnabled(!state.isReviewing());
        if (mseSave != null) mseSave.setVisible(!state.isReviewing());
        mseLabel.setText(state.isReviewing() && app.domain.MentalStatus.blank(m) ? "제출한 정신상태 평가가 없습니다." : " ");
    }

    /** 화면 테스트용: 정신상태 평가 칸에 입력하고 저장한다 */
    void fillMentalStatus(String level, String appearance, String mood, String thought, String perception, String orientation) {
        consciousnessBox.setSelectedItem(level);
        appearanceField.setText(appearance);
        moodField.setText(mood);
        thoughtField.setText(thought);
        perceptionField.setText(perception);
        orientationField.setText(orientation);
        saveMentalStatus();
    }

    /** 입력 영역 (제출한 기록 보기 중에는 숨긴다) */
    private JPanel formPanel;

    private JPanel buildForm(Consumer<Screen> onNavigate) {
        // 한 줄짜리 칸들(위)·서술(가운데)·활력징후와 버튼(아래). 반쪽 너비에서도 잘리지 않게 활력징후는 3열 격자로 둔다
        JPanel form = new JPanel(new BorderLayout(0, 4));
        formPanel = form;
        JPanel lines = new JPanel(new GridLayout(0, 1, 2, 2));
        JPanel bottom = new JPanel(new BorderLayout(0, 4));
        form.setBorder(BorderFactory.createTitledBorder("관찰 입력"));

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row1.add(new JLabel("시각(HH:mm)"));
        row1.add(timeField);
        row1.add(new JLabel("근무"));
        for (Shift s : Shift.values()) {
            JRadioButton b = new JRadioButton(s.name());
            shiftButtons.put(s, b);
            shiftGroup.add(b);
            row1.add(b);
        }
        lines.add(row1);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT));
        row2.add(new JLabel("태그"));
        for (String tag : ObservationController.TAGS) {
            JCheckBox box = new JCheckBox(tag);
            tagBoxes.add(box);
            row2.add(box);
        }
        lines.add(row2);

        JPanel row4 = new JPanel(new BorderLayout(6, 0));
        row4.add(new JLabel("처치(선택)"), BorderLayout.WEST);
        row4.add(interventionField, BorderLayout.CENTER);
        lines.add(row4);
        form.add(lines, BorderLayout.NORTH);

        JPanel row3 = new JPanel(new BorderLayout());
        row3.add(new JLabel("서술 "), BorderLayout.WEST);
        row3.add(new JScrollPane(narrativeArea), BorderLayout.CENTER);
        form.add(row3, BorderLayout.CENTER);

        JPanel row5 = new JPanel(new BorderLayout(6, 2));
        row5.add(new JLabel("활력징후(선택)"), BorderLayout.NORTH);
        JPanel vitalsGrid = new JPanel(new GridLayout(0, 3, 8, 4));
        for (Metric m : Metric.values()) {
            JTextField f = new JTextField(4);
            vitalFields.put(m, f);
            JPanel cell = new JPanel(new BorderLayout(4, 0));
            cell.add(new JLabel(m.label()), BorderLayout.WEST);
            cell.add(f, BorderLayout.CENTER);
            vitalsGrid.add(cell);
        }
        row5.add(vitalsGrid, BorderLayout.CENTER);
        bottom.add(row5, BorderLayout.NORTH);

        errorLabel.setForeground(new Color(0xC62828));
        bottom.add(errorLabel, BorderLayout.CENTER);

        // 반쪽 너비에서도 버튼 4개가 잘리지 않게 같은 폭 한 줄 격자
        JPanel buttons = new JPanel(new GridLayout(1, 0, 6, 0));
        JButton save = new JButton("관찰 기록 저장");
        save.addActionListener(e -> save());
        buttons.add(save);
        for (Screen s : new Screen[] {Screen.PATIENT, Screen.MEDICATION, Screen.SBAR}) {
            JButton b = new JButton(s.title() + "(으)로 이동");
            b.addActionListener(e -> onNavigate.accept(s));
            buttons.add(b);
        }
        bottom.add(buttons, BorderLayout.SOUTH);
        form.add(bottom, BorderLayout.SOUTH);
        return form;
    }

    /** 입력값을 모아 저장을 시도한다. 실패하면 입력은 그대로 두고 오류를 칸 이름과 함께 보여 준다. */
    private void save() {
        Shift shift = null;
        for (Map.Entry<Shift, JRadioButton> e : shiftButtons.entrySet()) {
            if (e.getValue().isSelected()) shift = e.getKey();
        }
        List<String> tags = new ArrayList<>();
        for (JCheckBox b : tagBoxes) if (b.isSelected()) tags.add(b.getText());
        Map<Metric, String> vitals = new EnumMap<>(Metric.class);
        vitalFields.forEach((m, f) -> vitals.put(m, f.getText()));

        SaveResult r = controller.save(timeField.getText(), shift, tags, narrativeArea.getText(),
                interventionField.getText(), vitals);
        if (r.saved()) {
            clearForm();
            errorLabel.setForeground(Theme.GREEN);
            errorLabel.setText("저장했습니다.");
            refreshLists();
        } else {
            errorLabel.setForeground(Theme.RED);
            errorLabel.setText("<html>" + String.join("<br>", r.errors().byField().values()) + "</html>");
        }
    }

    private void clearForm() {
        timeField.setText("");
        shiftGroup.clearSelection();
        tagBoxes.forEach(b -> b.setSelected(false));
        narrativeArea.setText("");
        interventionField.setText("");
        vitalFields.values().forEach(f -> f.setText(""));
    }

    /** 현재 케이스로 브리핑·목록·차트를 다시 채운다. */
    @Override
    public void reload() {
        PatientCase c = state.currentCase();
        briefing.setText(RawNotesView.text(c));
        briefing.setCaretPosition(0);
        if (briefingCard != null) briefingCard.setBorder(Theme.card(RawNotesView.title(c)));
        errorLabel.setText(" ");
        if (formPanel != null) formPanel.setVisible(!state.isReviewing()); // 읽기 전용: 제출한 관찰만 보인다
        showMentalStatus();
        refreshLists();
    }

    private void refreshLists() {
        logPanel.removeAll();
        List<ObservationController.TimelineRow> rows = controller.timeline();
        if (rows.isEmpty()) logPanel.add(new JLabel("관찰 기록이 없습니다."));
        else logPanel.add(tableRow(new JLabel("날짜·시간"), new JLabel("내용"), new JLabel("서명"), true));
        for (ObservationController.TimelineRow row : rows) {
            logPanel.add(javax.swing.Box.createVerticalStrut(6));
            logPanel.add(logRow(row, controller.dateTime(row), controller.signature(row)));
        }
        logPanel.revalidate();
        logPanel.repaint();
        refreshChart();
    }

    private void refreshChart() {
        Metric m = (Metric) metricBox.getSelectedItem();
        if (m == null) m = Metric.values()[0];
        chart.setData(m.label(), m.unit(), controller.chartPoints(m), m.axisMin(), m.axisMax(), m.tick());
    }

    /** 표 한 줄: 날짜·시간(왼쪽, 고정 폭) | 내용(가운데) | 서명(오른쪽, 고정 폭) */
    private static JPanel tableRow(java.awt.Component when, java.awt.Component content, java.awt.Component sign, boolean header) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        for (java.awt.Component c : new java.awt.Component[] {when, sign}) {
            c.setPreferredSize(new java.awt.Dimension(c == when ? 118 : 84, c.getPreferredSize().height));
        }
        if (header) for (java.awt.Component c : new java.awt.Component[] {when, content, sign}) {
            c.setFont(Theme.font(java.awt.Font.BOLD, 13f));
            c.setForeground(Theme.MUTED);
        }
        JPanel w = new JPanel(new BorderLayout());
        w.setOpaque(false);
        w.add(when, BorderLayout.NORTH);
        JPanel s = new JPanel(new BorderLayout());
        s.setOpaque(false);
        s.add(sign, BorderLayout.NORTH);
        p.add(w, BorderLayout.WEST);
        p.add(content, BorderLayout.CENTER);
        p.add(s, BorderLayout.EAST);
        p.setAlignmentX(LEFT_ALIGNMENT);
        return p;
    }

    /** 관찰 기록 한 줄: 날짜·시간 | 출처 배지(기존 파랑·학생 주황)와 줄바꿈되는 글 | 서명 (D38). */
    private static JPanel logRow(ObservationController.TimelineRow row, String dateTime, String signature) {
        JPanel p = new JPanel(new BorderLayout(8, 0));
        p.setOpaque(false);
        JLabel badge = row.fromCase() ? Theme.badge("기존", Theme.BLUE, Theme.BLUE_BG)
                : Theme.badge("학생", Theme.ORANGE, Theme.ORANGE_BG);
        JPanel badgeWrap = new JPanel(new BorderLayout());
        badgeWrap.setOpaque(false);
        badgeWrap.add(badge, BorderLayout.NORTH);
        var e = row.entry();
        JTextArea text = new JTextArea((e.shift() == null ? "" : e.shift().name()) + "  "
                + String.join(", ", e.tags()) + "\n" + (e.narrative() == null ? "" : e.narrative()));
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setOpaque(false);
        text.setForeground(Theme.TEXT);
        p.add(badgeWrap, BorderLayout.WEST);
        p.add(text, BorderLayout.CENTER);
        JLabel sign = new JLabel(signature);
        sign.setName("signature");
        return tableRow(new JLabel(dateTime), p, sign, false);
    }
}
