package app.ui;

import java.awt.BorderLayout;
import java.awt.Color;
import app.domain.Attempt;
import java.awt.GridLayout;
import java.util.function.Supplier;
import javax.swing.DefaultListModel;
import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

/**
 * 개인 메인 화면. 실습 시작(기본 케이스, AI 생성은 비활성+이유)과 평가지표·과거 기록 목록을 보여 준다.
 * 기록을 누르면 결과 화면(ResultPanel)으로 연다.
 * 로직은 HomeController가 맡고, 이 패널은 배치와 버튼 이벤트만 다룬다.
 */
public class HomePanel extends JPanel implements Reloadable {
    private final HomeController controller;
    private final Runnable onChanged;
    private final JLabel messageLabel = new JLabel(" ");
    /** AI 생성 버튼과 꺼짐 이유 (AI 서버 주소를 바꾸면 reload에서 다시 맞춘다) */
    private final JButton aiButton = new JButton("AI로 새 케이스 생성");
    private final JLabel aiReason = new JLabel(" ");
    /** "AI 환자 준비 중" 표시 (미리 만들기, D41) */
    private final JLabel preparingLabel = new JLabel(" ");
    private boolean generating;
    private final Supplier<ResultView> resultViewSupplier;
    private final JTextArea metricsArea = new JTextArea(5, 40);
    /** 과거 기록을 누르면 결과 화면으로 연다 (polish B-4). Main에서 정한다. */
    private java.util.function.Consumer<Attempt> onOpen = a -> { };
    private final DefaultListModel<Attempt> historyModel = new DefaultListModel<>();
    private final JList<Attempt> historyList = new JList<>(historyModel);
    /** '내가 만든 AI 환자' 목록 (D40): 줄마다 실습 시작 버튼과 지우기 버튼 */
    private final JPanel savedRows = new JPanel(new GridLayout(0, 1, 0, 4));
    /** 지우기 확인 대화상자 (테스트에서 바꿀 수 있게 함수로 둔다) */
    private java.util.function.Predicate<String> confirmDelete = m -> javax.swing.JOptionPane.showConfirmDialog(
            this, m, "AI 환자 지우기", javax.swing.JOptionPane.YES_NO_OPTION,
            javax.swing.JOptionPane.WARNING_MESSAGE) == javax.swing.JOptionPane.YES_OPTION;

    /** onChanged: 화면 이동 후 MainFrame을 갱신하는 콜백. */
    public HomePanel(HomeController controller, Runnable onChanged) {
        this(controller, onChanged, () -> null);
    }

    /** resultViewSupplier: 로그인한 사용자의 기록 조회기를 돌려주는 함수 (로그인 전이면 null). */
    public HomePanel(HomeController controller, Runnable onChanged, Supplier<ResultView> resultViewSupplier) {
        super(new BorderLayout(12, 12));
        this.resultViewSupplier = resultViewSupplier;
        this.controller = controller;
        this.onChanged = onChanged;
        setBorder(BorderFactory.createEmptyBorder(16, 16, 16, 16));
        // 메시지 줄(안내·오류)은 맨 위에 둔다. 아래쪽에 두면 과거 기록이 늘어 스크롤 밖으로 밀려
        // 'AI 환자 준비 중'(생성 버튼 아래 줄)만 보이고 안내가 안 보였다 (v0.1.6 Windows 확인)
        messageLabel.setName("homeMessage");
        messageLabel.setForeground(new Color(0xB91C1C));
        JPanel start = new JPanel(new BorderLayout(6, 6));
        start.setOpaque(false);
        start.add(messageLabel, BorderLayout.NORTH);
        start.add(buildStartArea(), BorderLayout.CENTER);
        JPanel top = new JPanel(new BorderLayout(12, 12));
        top.setOpaque(false);
        top.add(start, BorderLayout.NORTH);
        top.add(buildSavedArea(), BorderLayout.CENTER);
        add(top, BorderLayout.NORTH);
        add(buildRecordArea(), BorderLayout.CENTER);
    }

    /** 실습 시작 영역: 기본 케이스 버튼과 AI 생성 버튼(비활성 시 이유 표시). */
    private JPanel buildStartArea() {
        JPanel area = new JPanel(new GridLayout(0, 1, 0, 6));
        area.setBorder(BorderFactory.createTitledBorder("실습 시작"));
        area.add(new JLabel(controller.defaultCaseDescription()));
        JButton start = new JButton("실습 시작");
        start.addActionListener(e -> {
            String error = controller.startDefaultPractice();
            messageLabel.setText(error == null ? " " : error);
            onChanged.run();
        });
        area.add(start);
        JButton ai = aiButton;
        ai.setEnabled(controller.aiGenerationAvailable());
        // AI 호출은 수 초~수십 초가 걸릴 수 있어 SwingWorker로 백그라운드에서 실행한다.
        ai.addActionListener(e -> {
            // 미리 만들어 둔 환자가 있으면 기다리지 않고 바로 시작한다 (D41)
            if (controller.hasPrepared()) {
                String error = controller.startPrepared();
                messageLabel.setForeground(error == null ? Theme.BLUE : new Color(0xB91C1C));
                messageLabel.setText(error == null ? HomeController.PREPARED_START : error);
                onChanged.run();
                return;
            }
            start.setEnabled(false);
            ai.setEnabled(false);
            generating = true;
            messageLabel.setText(controller.generatingText(1));
            // 시도마다 "생성 중 (n/5)"를 화면 스레드에 알린다 (publish → process)
            new javax.swing.SwingWorker<app.cases.CaseGenerator.Result, Integer>() {
                @Override
                protected app.cases.CaseGenerator.Result doInBackground() {
                    return controller.generateCase(n -> publish(n));
                }

                @Override
                protected void process(java.util.List<Integer> chunks) {
                    if (generating && !chunks.isEmpty()) messageLabel.setText(controller.generatingText(chunks.get(chunks.size() - 1)));
                }

                @Override
                protected void done() {
                    generating = false;
                    start.setEnabled(true);
                    ai.setEnabled(controller.aiGenerationAvailable());
                    try {
                        String notice = controller.applyGenerated(get());
                        messageLabel.setText(notice == null ? " " : notice);
                        onChanged.run();
                    } catch (Exception ex) {
                        Throwable cause = ex.getCause() == null ? ex : ex.getCause();
                        messageLabel.setText("케이스를 불러오지 못했습니다: " + cause.getMessage());
                    }
                }
            }.execute();
        });
        area.add(ai);
        area.add(aiReason);
        preparingLabel.setName("preparing");
        preparingLabel.setForeground(Theme.BLUE);
        area.add(preparingLabel);
        refreshAiButton();
        return area;
    }

    /** AI 생성 버튼과 이유 문구를 지금 AI 상태에 맞춘다. */
    public void refreshAiButton() {
        // 로그인 뒤 AI가 켜져 있으면 1명을 미리 만든다 (아직 시작하지 않은 AI 환자가 있으면 만들지 않음, D41)
        if (controller.startPrefetch(() -> javax.swing.SwingUtilities.invokeLater(this::afterPrefetch))) refreshSaved();
        boolean preparing = controller.preparing();
        if (!generating) aiButton.setEnabled(controller.aiGenerationAvailable() && !preparing);
        aiButton.setText(preparing ? "AI 환자 준비 중…" : controller.hasPrepared()
                ? "AI로 새 케이스 생성 (미리 만든 환자로 바로 시작)" : "AI로 새 케이스 생성");
        aiReason.setText(controller.aiGenerationAvailable() ? " " : controller.aiGenerationReason());
        preparingLabel.setText(preparing ? HomeController.PREPARING_TEXT : " ");
    }

    /** 미리 만들기가 끝났을 때 (화면 스레드) */
    private void afterPrefetch() {
        refreshSaved();
        boolean preparing = controller.preparing();
        if (!generating) aiButton.setEnabled(controller.aiGenerationAvailable() && !preparing);
        aiButton.setText(controller.hasPrepared() ? "AI로 새 케이스 생성 (미리 만든 환자로 바로 시작)" : "AI로 새 케이스 생성");
        preparingLabel.setText(preparing ? HomeController.PREPARING_TEXT : " ");
    }

    /** 메시지 줄 문구 (테스트용) */
    String messageText() { return messageLabel.getText(); }

    /** 준비 중 표시 문구 (테스트용) */
    String preparingText() { return preparingLabel.getText(); }

    /** AI 생성 버튼 (테스트용) */
    JButton aiButton() { return aiButton; }

    /** '내가 만든 AI 환자' 영역: 최근 것이 위. 누르면 그 환자로 새 실습, 지우기는 확인 뒤 파일만 지운다. */
    private JPanel buildSavedArea() {
        JPanel area = new JPanel(new BorderLayout(6, 6));
        area.setBorder(BorderFactory.createTitledBorder("내가 만든 AI 환자"));
        savedRows.setOpaque(false);
        area.add(savedRows, BorderLayout.CENTER);
        JLabel hint = new JLabel("AI로 만든 환자는 여기에 저장됩니다. 누르면 그 환자로 새 실습을 시작합니다. 다른 사용자에게는 보이지 않습니다.");
        hint.setForeground(Theme.MUTED);
        area.add(hint, BorderLayout.SOUTH);
        refreshSaved();
        return area;
    }

    /** 지우기 확인 방식을 바꾼다 (테스트용). */
    void setConfirmDelete(java.util.function.Predicate<String> confirm) { this.confirmDelete = confirm; }

    /** 저장한 AI 환자 목록을 다시 그린다. */
    public void refreshSaved() {
        savedRows.removeAll();
        var list = controller.savedCases();
        if (list.isEmpty()) {
            JLabel empty = new JLabel(HomeController.EMPTY_SAVED);
            empty.setForeground(Theme.MUTED);
            savedRows.add(empty);
        }
        for (var s : list) {
            JPanel row = new JPanel(new BorderLayout(6, 0));
            row.setOpaque(false);
            JButton open = new JButton(HomeController.savedLine(s) + "   ›");
            open.setName("savedOpen:" + s.caseId());
            open.setHorizontalAlignment(javax.swing.SwingConstants.LEFT);
            open.addActionListener(e -> {
                String error = controller.startSaved(s.caseId());
                messageLabel.setText(error == null ? " " : error);
                onChanged.run();
            });
            JButton del = new JButton("지우기");
            del.setName("savedDelete:" + s.caseId());
            del.addActionListener(e -> {
                if (!confirmDelete.test(HomeController.deleteConfirmText(s))) return;
                messageLabel.setText(controller.deleteSaved(s.caseId()) ? " " : "지우지 못했습니다: " + s.caseId());
                refreshSaved();
            });
            row.add(open, BorderLayout.CENTER);
            row.add(del, BorderLayout.EAST);
            savedRows.add(row);
        }
        savedRows.revalidate();
        savedRows.repaint();
    }

    /** 기록을 눌렀을 때 할 일을 정한다 (결과 화면 열기). */
    public void setOnOpen(java.util.function.Consumer<Attempt> onOpen) { this.onOpen = onOpen; }

    /** 평가지표와 과거 기록 목록. 기록을 누르면 결과 화면이 열린다. */
    private JPanel buildRecordArea() {
        JPanel area = new JPanel(new BorderLayout(6, 6));
        area.setBorder(BorderFactory.createTitledBorder("평가지표 · 과거 기록"));
        metricsArea.setEditable(false);
        area.add(new JScrollPane(metricsArea), BorderLayout.NORTH);
        historyList.setVisibleRowCount(8);
        area.add(new JScrollPane(historyList), BorderLayout.CENTER);
        JLabel hint = new JLabel("기록을 누르면 결과 화면이 열립니다. 결과 화면에서 기록을 내보낼 수 있습니다.");
        hint.setForeground(Theme.MUTED);
        area.add(hint, BorderLayout.SOUTH);
        historyList.addListSelectionListener(e -> {
            if (e.getValueIsAdjusting()) return;
            Attempt a = historyList.getSelectedValue();
            if (a != null) onOpen.accept(a);
        });
        historyList.setCellRenderer((l, v, i, sel, foc) -> {
            JLabel label = new JLabel("  " + ResultView.historyLine(v) + "   ›");
            label.setOpaque(true);
            label.setBorder(BorderFactory.createEmptyBorder(6, 4, 6, 4));
            label.setBackground(sel ? l.getSelectionBackground() : l.getBackground());
            return label;
        });
        refreshRecords();
        return area;
    }

    @Override
    public void reload() {
        refreshAiButton();
        refreshRecords();
        refreshSaved();
        String notice = controller.takeHomeNotice();
        // 안내(파란색)와 오류(빨간색)를 색으로 구분한다
        messageLabel.setForeground(notice != null ? Theme.BLUE : new Color(0xB91C1C));
        if (notice != null) messageLabel.setText(notice);
    }

    /** 로그인한 사용자의 저장 기록으로 평가지표와 목록을 갱신한다. 로그인 전이면 안내만 둔다. */
    public void refreshRecords() {
        ResultView view = resultViewSupplier.get();
        historyModel.clear();
        if (view == null) {
            metricsArea.setText("평가지표: 로그인 후 표시됩니다.");
            return;
        }
        metricsArea.setText(String.join("\n", view.metrics()));
        view.history().forEach(historyModel::addElement);
        if (historyModel.isEmpty()) metricsArea.append("\n아직 저장된 실습 기록이 없습니다.");
    }
}
