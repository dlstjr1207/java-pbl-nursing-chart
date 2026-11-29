package app.tools;

import app.Main;
import app.domain.Attempt;
import app.ui.AppState;
import app.ui.HomePanel;
import app.ui.LoginPanel;
import app.ui.MainFrame;
import app.ui.ResultPanel;
import app.ui.Screen;

import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import java.awt.Component;
import java.awt.Container;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 간호학과 검토용 화면 사진 도구 (개발용, 프로그램에 포함 안 됨).
 * 새 실습을 만들지 않고, demo01로 로그인해 개인 메인의 과거 기록(PC-01, AI 환자)을 다시 보기로 열어 그린다.
 * 창은 화면에 띄우지 않고 컴포넌트만 1.5배로 그린다(글자가 잘 읽히게). 긴 화면은 창을 내용 길이만큼 늘려 그린 뒤
 * 빈 줄에서 잘라 여러 장(05-1, 05-2 …)으로 나눈다. 비밀번호는 파일에서 읽고, 로그인 화면은 비밀번호 칸을 비운 채 그린다.
 * 사진마다 화면 글에 비밀번호·주소(http)·trycloudflare가 있으면 저장하지 않고 멈춘다.
 * 사용: ReviewShots &lt;PC-01 폴더&gt; &lt;AI 폴더&gt; &lt;비밀번호 파일&gt; &lt;PC-01 기록 번호&gt; &lt;AI 기록 번호&gt;
 */
public final class ReviewShots {
    private static final int W = 1440;
    private static final int H = 1000;
    private static final double SCALE = 1.5;
    /** 한 장의 높이(논리 픽셀)와 앞 장과 겹치는 높이 */
    private static final int PAGE = 1000;
    private static final int OVERLAP = 60;

    private static MainFrame frame;
    private static AppState state;
    private static String pw;
    private static final List<String> made = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        File pcDir = new File(args[0]);
        File aiDir = new File(args[1]);
        pcDir.mkdirs();
        aiDir.mkdirs();
        pw = Files.readString(Path.of(args[2])).strip();
        long pcId = Long.parseLong(args[3]);
        long aiId = Long.parseLong(args[4]);
        try {
            edt(() -> {
                MainFrame.installTheme();
                frame = Main.createFrame(Path.of("config", "db.properties"),
                        Path.of(System.getProperty("user.home"), ".nursing-chart-trainer"), Path.of("config", "ai.properties"));
                frame.pack();
                frame.setSize(W, H);
                state = (AppState) get(frame, "state");
            });
            if (onEdt(() -> state.notices().contains(AppState.FILE_MODE_NOTICE))) throw new IllegalStateException("DB에 연결되지 않아 멈춤");

            // 01 로그인: 아이디만 넣고 비밀번호 칸은 비운 채 그린다
            edt(() -> {
                LoginPanel lp = first(frame.getRootPane(), LoginPanel.class);
                ((JTextField) get(lp, "idField")).setText("demo01");
                ((JPasswordField) get(lp, "pwField")).setText("");
            });
            screen(pcDir, "01", "로그인", false);
            edt(() -> {
                LoginPanel lp = first(frame.getRootPane(), LoginPanel.class);
                ((JPasswordField) get(lp, "pwField")).setText(pw);
                button(lp, "로그인").doClick();
                System.out.println("로그인 안내: " + ((JLabel) get(lp, "message")).getText() + " / "
                        + ((JLabel) get(lp, "idError")).getText() + " / " + ((JLabel) get(lp, "pwError")).getText());
            });
            if (!"HOME".equals(onEdt(() -> state.current().name()))) throw new IllegalStateException("로그인 실패: " + onEdt(() -> state.current().name()));

            // 02 개인 메인 (과거 기록 목록·점수). AI 폴더 01은 같은 화면의 AI 생성 버튼 부분
            screen(pcDir, "02", "개인메인", true);
            screen(aiDir, "01", "AI환자-생성-개인메인", true);

            record(pcDir, pcId, 3);
            edt(() -> frame.show(Screen.HOME));
            record(aiDir, aiId, 2);
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            System.out.println("만든 사진 " + made.size() + "장");
            System.exit(0);
        }
    }

    /** 과거 기록을 열어 환자 정보 → 관찰 → 투약 → SBAR → 결과 → AI 해설 → 기록 비교 순서로 그린다 */
    private static void record(File dir, long id, int start) throws Exception {
        edt(() -> {
            HomePanel home = first(frame.getRootPane(), HomePanel.class);
            home.reload();
            @SuppressWarnings("unchecked")
            var list = (JList<Attempt>) get(home, "historyList");
            for (int i = 0; i < list.getModel().getSize(); i++) {
                if (list.getModel().getElementAt(i).attemptId() == id) list.setSelectedIndex(i);
            }
        });
        Attempt a = onEdt(state::resultAttempt);
        if (a == null || a.attemptId() != id) throw new IllegalStateException("기록을 열지 못함: " + id);
        System.out.println("열림: 번호 " + a.attemptId() + ", 케이스 " + a.caseId() + ", 점수 " + a.score());
        int n = start;
        // 결과 화면: '잘 작성한 내용'을 펼친다 (맞은 것도 보이게)
        edt(() -> {
            JButton toggle = findButtonStarting(frame.getRootPane(), "▸ 잘 작성한 내용");
            if (toggle != null) toggle.doClick();
        });
        BufferedImage result = tallImage();
        int[] cuts = lastCuts;

        edt(() -> frame.show(Screen.PATIENT));
        screen(dir, num(n++), "환자정보", true);
        edt(() -> frame.show(Screen.OBSERVATION));
        screen(dir, num(n++), "관찰기록-정신상태평가", true);
        edt(() -> frame.show(Screen.MEDICATION));
        screen(dir, num(n++), "투약기록", true);
        edt(() -> frame.show(Screen.SBAR));
        screen(dir, num(n++), "SBAR-인계기록", true);
        edt(() -> button(frame.getRootPane(), "결과로 돌아가기").doClick());
        // 결과(총점~잘 작성한 내용) / AI 해설 / 내가 제출한 기록·모범 기록 비교
        save(dir, num(n++), "결과-점수와-점검", result, 0, cuts[0]);
        save(dir, num(n++), "AI해설", result, cuts[1], result.getHeight());
        save(dir, num(n), "제출기록과-모범기록-비교", result, cuts[0], cuts[1]);
    }

    private static String num(int n) {
        return String.format("%02d", n);
    }

    /** 결과 화면의 자를 위치(논리 픽셀 → 그림 픽셀): [내가 제출한 기록 시작, AI 해설 시작] */
    private static int[] resultCuts() {
        {
            ResultPanel rp = first(frame.getRootPane(), ResultPanel.class);
            JPanel body = (JPanel) get(rp, "body");
            // 카드 순서: 머리, (다시 보기), 막대, 고칠 점, (피드백), 잘 작성한 내용, 내가 제출한 기록, 모범 기록, AI 해설
            List<Component> cards = new ArrayList<>();
            for (Component c : body.getComponents()) if (c instanceof JPanel) cards.add(c);
            Component mine = cards.get(cards.size() - 3);
            Component ai = cards.get(cards.size() - 1);
            int y1 = SwingUtilities.convertPoint(mine.getParent(), mine.getLocation(), frame.getRootPane()).y - 6;
            int y2 = SwingUtilities.convertPoint(ai.getParent(), ai.getLocation(), frame.getRootPane()).y - 6;
            return new int[] {(int) (y1 * SCALE), (int) (y2 * SCALE)};
        }
    }

    /** 마지막으로 길게 그린 결과 화면의 자를 위치 */
    private static int[] lastCuts;

    /** 지금 화면을 그리고, 길면 여러 장으로 나눠 저장한다 */
    private static void screen(File dir, String no, String name, boolean tall) throws Exception {
        BufferedImage img = tall ? tallImage() : onEdt(ReviewShots::paint);
        save(dir, no, name, img, 0, img.getHeight());
    }

    /** 화면 안 스크롤이 모두 사라질 때까지 창을 늘려 그린 뒤 창 크기를 되돌린다 */
    private static BufferedImage tallImage() throws Exception {
        return onEdt(() -> {
            int h = H;
            for (int i = 0; i < 30; i++) {
                frame.setSize(W, h);
                frame.refresh();
                layout();
                int need = overflow(frame.getRootPane());
                if (need <= 0) break;
                if (i > 0) growInner(frame.getRootPane()); // 창을 늘려도 안 커지는 고정 높이 칸은 칸 자체를 늘린다
                h = Math.min(h + need + 20, 12000);
            }
            BufferedImage img = paint();
            if (state.current() == Screen.RESULT) lastCuts = resultCuts();
            frame.setSize(W, H);
            frame.refresh();
            return img;
        });
    }

    /** 내용이 넘치는 스크롤 칸의 선호 높이를 내용 높이로 늘린다 (긴 입력칸 글은 처음부터 보이게 커서를 앞으로) */
    private static void growInner(Container root) {
        for (Component c : root.getComponents()) {
            if (!c.isVisible()) continue;
            if (c instanceof JScrollPane sp && sp.getViewport().getView() != null) {
                Component v = sp.getViewport().getView();
                int over = v.getPreferredSize().height - sp.getViewport().getHeight();
                if (over > 0) sp.setPreferredSize(new java.awt.Dimension(sp.getPreferredSize().width, sp.getHeight() + over + 4));
            }
            if (c instanceof Container k) growInner(k);
        }
    }

    private static void caretsToStart(Container root) {
        for (Component c : root.getComponents()) {
            if (c instanceof JTextField t) {
                t.setCaretPosition(0);
                t.setScrollOffset(0);
            }
            if (c instanceof Container k) caretsToStart(k);
        }
    }

    /** 보이는 스크롤 영역 중 내용이 넘치는 가장 큰 높이 */
    private static int overflow(Container root) {
        int max = 0;
        for (Component c : root.getComponents()) {
            if (!c.isVisible()) continue;
            if (c instanceof JScrollPane sp && sp.getViewport().getView() != null) {
                Component v = sp.getViewport().getView();
                int over = Math.max(v.getPreferredSize().height, v.getHeight()) - sp.getViewport().getHeight();
                if (v.getPreferredSize().height > sp.getViewport().getHeight()) max = Math.max(max, over);
            }
            if (c instanceof Container k) max = Math.max(max, overflow(k));
        }
        return max;
    }

    /** [from, to) 구간을 한 장 높이로 나눠 저장한다. 자르는 곳은 글이 없는 빈 줄로 당긴다 */
    private static void save(File dir, String no, String name, BufferedImage img, int from, int to) throws Exception {
        check(name);
        int page = (int) (PAGE * SCALE);
        List<int[]> parts = new ArrayList<>();
        int y = from;
        while (y < to) {
            int end = Math.min(y + page, to);
            if (end < to) end = blankRow(img, end, y + page / 2);
            parts.add(new int[] {y, end});
            if (end >= to) break;
            y = Math.max(end - (int) (OVERLAP * SCALE), y + 1);
            if (to - y < 120) break; // 남은 부분이 겹친 부분뿐이면 끝
        }
        for (int i = 0; i < parts.size(); i++) {
            int[] p = parts.get(i);
            String file = parts.size() == 1 ? no + "-" + name + ".png" : no + "-" + (i + 1) + "-" + name + ".png";
            ImageIO.write(img.getSubimage(0, p[0], img.getWidth(), p[1] - p[0]), "png", new File(dir, file));
            made.add(dir.getName() + "/" + file);
            System.out.println(dir.getName() + "/" + file);
        }
    }

    /** end부터 위로 올라가며 한 줄 전체가 같은 색인 줄을 찾는다 (없으면 end) */
    private static int blankRow(BufferedImage img, int end, int min) {
        for (int y = end; y > min; y--) {
            int first = img.getRGB(img.getWidth() / 4, y);
            boolean same = true;
            for (int x = img.getWidth() / 4; x < img.getWidth() - 40; x += 2) {
                if (img.getRGB(x, y) != first) {
                    same = false;
                    break;
                }
            }
            if (same) return y;
        }
        return end;
    }

    /** 화면 글에 비밀번호·주소가 보이면 멈춘다 */
    private static void check(String name) throws Exception {
        String all = onEdt(() -> {
            StringBuilder sb = new StringBuilder();
            collect(frame.getRootPane(), sb);
            return sb.toString();
        });
        if ((!pw.isEmpty() && all.contains(pw)) || all.contains("http://") || all.contains("https://") || all.contains("trycloudflare")) {
            throw new IllegalStateException("화면에 비밀번호나 주소가 있어 저장하지 않음: " + name);
        }
    }

    private static void collect(Container root, StringBuilder sb) {
        for (Component c : root.getComponents()) {
            if (!c.isVisible()) continue;
            if (c instanceof JLabel l && l.getText() != null) sb.append(l.getText()).append('\n');
            if (c instanceof AbstractButton b && b.getText() != null) sb.append(b.getText()).append('\n');
            if (c instanceof JPasswordField p) sb.append(new String(p.getPassword())).append('\n');
            else if (c instanceof JTextComponent t) sb.append(t.getText()).append('\n');
            if (c instanceof JList<?> list) {
                for (int i = 0; i < list.getModel().getSize(); i++) sb.append(list.getModel().getElementAt(i)).append('\n');
            }
            if (c instanceof Container k) collect(k, sb);
        }
    }

    private static void layout() {
        for (int i = 0; i < 2; i++) {
            invalidateAll(frame.getRootPane());
            frame.validate();
            frame.getRootPane().validate();
        }
    }

    private static BufferedImage paint() {
        caretsToStart(frame.getRootPane());
        layout();
        caretsToStart(frame.getRootPane());
        JRootPane root = frame.getRootPane();
        BufferedImage img = new BufferedImage((int) (root.getWidth() * SCALE), (int) (root.getHeight() * SCALE), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.scale(SCALE, SCALE);
        root.paint(g);
        g.dispose();
        return img;
    }

    // ---------- 도우미 (DemoSession과 같은 방식) ----------

    interface Body {
        void run() throws Exception;
    }

    private static void edt(Body b) throws Exception {
        AtomicReference<Exception> err = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            try {
                b.run();
            } catch (Exception e) {
                err.set(e);
            }
        });
        if (err.get() != null) throw err.get();
    }

    private static <T> T onEdt(Callable<T> c) throws Exception {
        AtomicReference<T> v = new AtomicReference<>();
        edt(() -> v.set(c.call()));
        return v.get();
    }

    private static Object get(Object o, String name) {
        try {
            for (Class<?> k = o.getClass(); k != null; k = k.getSuperclass()) {
                try {
                    Field f = k.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(o);
                } catch (NoSuchFieldException ignored) {
                    // 부모 클래스에서 찾는다
                }
            }
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("필드 없음: " + name);
    }

    private static <T> T first(Container root, Class<T> type) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c) && visible(c)) return type.cast(c);
            if (c instanceof Container k) {
                T f = first(k, type);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static boolean visible(Component c) {
        for (Component p = c; p != null && !(p instanceof JRootPane); p = p.getParent()) if (!p.isVisible()) return false;
        return true;
    }

    private static JButton button(Container root, String text) {
        JButton b = findButtonStarting(root, text);
        if (b == null || !b.getText().equals(text)) throw new IllegalStateException("버튼 없음: " + text);
        return b;
    }

    private static JButton findButtonStarting(Container root, String text) {
        for (Component c : root.getComponents()) {
            if (c instanceof JButton b && b.getText() != null && b.getText().startsWith(text) && visible(b)) return b;
            if (c instanceof Container k) {
                JButton f = findButtonStarting(k, text);
                if (f != null) return f;
            }
        }
        return null;
    }

    private static void invalidateAll(Component c) {
        c.invalidate();
        if (c instanceof Container k) for (Component x : k.getComponents()) invalidateAll(x);
    }
}
