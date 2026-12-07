package app.ui;

import app.ui.ObservationController.ChartPoint;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.awt.event.MouseMotionListener;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import javax.swing.ToolTipManager;

/**
 * 활력징후 추이 차트. 새 라이브러리 없이 Graphics2D로 선과 점을 직접 그린다.
 * 기존 기록은 속이 찬 파란 점, 학생 기록은 속이 빈 주황 점으로 출처를 구분한다.
 * 점마다 값을 작은 글자로 쓰고(이웃 글자와 겹치면 점 아래로 비킨다), 점에 마우스를 올리면
 * "시각 · 항목 · 값(단위) · 기존/학생 기록" 툴팁을 보인다 (데모데이 피드백).
 */
public class VitalChartPanel extends JPanel implements MouseListener, MouseMotionListener {
    private static final Color CASE_COLOR = new Color(0x2F6FDE);
    private static final Color STUDENT_COLOR = new Color(0xE07B00);
    private static final int PAD_L = 48;
    private static final int PAD_R = 16;
    private static final int PAD_T = 24;
    private static final int PAD_B = 30;
    /** 마우스가 점에서 이 거리(px) 안이면 그 점의 툴팁을 보인다 */
    static final int HIT_RADIUS = 8;

    private List<ChartPoint> points = new ArrayList<>();
    private String title = "";
    private String unit = "";
    /** 세로축 최소 범위와 눈금 간격 (NaN이면 값에 맞춰 자동). */
    private double axisMin = Double.NaN;
    private double axisMax = Double.NaN;
    private double tick = Double.NaN;
    /** 마우스가 올라간 점 (없으면 -1) */
    private int hover = -1;

    public VitalChartPanel() {
        setPreferredSize(new Dimension(420, 220));
        setBackground(Color.WHITE);
        addMouseListener(this);
        addMouseMotionListener(this);
        // 툴팁 글은 getToolTipText(MouseEvent)가 마우스 위치마다 정한다. setToolTipText(null)로
        // 등록이 풀렸다 걸리면 실제 창에서 툴팁이 안 뜨므로, 처음에 한 번만 등록해 둔다.
        ToolTipManager.sharedInstance().registerComponent(this);
    }

    /** 그릴 점과 제목을 바꾸고 다시 그린다. 세로축은 값에 맞춰 자동으로 잡는다. */
    public void setData(String title, List<ChartPoint> points) {
        setData(title, "", points, Double.NaN, Double.NaN, Double.NaN);
    }

    /** 단위 없이 세로축 범위를 정해 그린다 (기존 호출용). */
    public void setData(String title, List<ChartPoint> points, double axisMin, double axisMax, double tick) {
        setData(title, "", points, axisMin, axisMax, tick);
    }

    /**
     * 세로축 최소 범위(axisMin~axisMax)와 눈금 간격을 정해 그린다 (polish 7). 값이 범위 밖이면 눈금 단위로 넓힌다.
     * unit은 툴팁에 붙이는 단위다.
     */
    public void setData(String title, String unit, List<ChartPoint> points, double axisMin, double axisMax, double tick) {
        this.title = title;
        this.unit = unit == null ? "" : unit;
        this.points = new ArrayList<>(points);
        this.axisMin = axisMin;
        this.axisMax = axisMax;
        this.tick = tick;
        this.hover = -1;
        repaint();
    }

    /** 실제로 쓰는 세로축 범위 {min, max} (테스트·확인용). */
    public double[] axisRange() {
        if (Double.isNaN(axisMin)) return autoRange();
        double min = axisMin;
        double max = axisMax;
        for (ChartPoint p : points) {
            while (p.value() < min) min -= tick;
            while (p.value() > max) max += tick;
        }
        return new double[] {min, max};
    }

    private double[] autoRange() {
        double min = Double.MAX_VALUE;
        double max = -Double.MAX_VALUE;
        for (ChartPoint p : points) {
            min = Math.min(min, p.value());
            max = Math.max(max, p.value());
        }
        if (points.isEmpty()) return new double[] {0, 1};
        if (max - min < 1e-9) { min -= 1; max += 1; } // 값이 하나뿐이어도 그릴 수 있게
        double margin = (max - min) * 0.1;
        return new double[] {min - margin, max + margin};
    }

    /** 현재 그려지는 점(테스트·확인용). */
    public List<ChartPoint> points() { return List.copyOf(points); }

    /** 점들의 화면 좌표 {x[], y[]}. 그리기·마우스 찾기·값 글자 위치가 같은 계산을 쓴다. */
    int[][] pointPositions() {
        int w = getWidth() - PAD_L - PAD_R;
        int h = getHeight() - PAD_T - PAD_B;
        int n = points.size();
        int[] xs = new int[n];
        int[] ys = new int[n];
        if (n == 0 || w <= 0 || h <= 0) return new int[][] {xs, ys};
        double[] range = axisRange();
        double min = range[0];
        double max = range[1];
        for (int i = 0; i < n; i++) {
            // 점은 시각순으로 같은 간격에 놓는다. 양 끝 시각 글자가 잘리지 않게 좌우 24px 안쪽에 놓는다
            int inner = Math.max(1, w - 48);
            xs[i] = n == 1 ? PAD_L + w / 2 : PAD_L + 24 + (int) Math.round(inner * i / (double) (n - 1));
            ys[i] = PAD_T + (int) Math.round(h * (max - points.get(i).value()) / (max - min));
        }
        return new int[][] {xs, ys};
    }

    /** 값 글자 글꼴 (작게) */
    private Font valueFont() {
        return getFont().deriveFont(Font.PLAIN, 11f);
    }

    /**
     * 점마다 값 글자를 둘 자리 (글자 상자). 먼저 점 위에 두고, 이미 놓은 글자와 겹치거나 그래프 위로 넘치면 점 아래로 비킨다.
     * 아래도 겹치면 겹침이 적은 쪽을 쓴다.
     */
    List<Rectangle> valueLabelBounds() {
        List<Rectangle> out = new ArrayList<>();
        int[][] pos = pointPositions();
        FontMetrics fm = getFontMetrics(valueFont());
        int h = getHeight() - PAD_B;
        for (int i = 0; i < points.size(); i++) {
            String s = format(points.get(i).value());
            int tw = fm.stringWidth(s);
            int th = fm.getAscent();
            int x = pos[0][i] - tw / 2;
            Rectangle above = new Rectangle(x, pos[1][i] - 7 - th, tw, th);
            Rectangle below = new Rectangle(x, pos[1][i] + 7, tw, th);
            int oa = overlaps(above, out) + (above.y < PAD_T - 4 ? 1 : 0);
            int ob = overlaps(below, out) + (below.y + below.height > h ? 1 : 0);
            out.add(oa <= ob ? above : below);
        }
        return out;
    }

    private static int overlaps(Rectangle r, List<Rectangle> placed) {
        int n = 0;
        for (Rectangle p : placed) if (p.intersects(r)) n++;
        return n;
    }

    /** (x, y)에서 HIT_RADIUS 안의 가장 가까운 점 번호 (없으면 -1) */
    int pointAt(int x, int y) {
        int[][] pos = pointPositions();
        int best = -1;
        double bestD = HIT_RADIUS + 0.5;
        for (int i = 0; i < points.size(); i++) {
            double d = Math.hypot(pos[0][i] - x, pos[1][i] - y);
            if (d <= bestD) { bestD = d; best = i; }
        }
        return best;
    }

    /** 점 하나의 툴팁 글: "시각 · 항목 · 값(단위) · 기존/학생 기록" */
    String tooltipFor(int i) {
        ChartPoint p = points.get(i);
        return p.time() + " · " + title + " · " + format(p.value()) + unit + " · " + (p.fromCase() ? "기존 기록" : "학생 기록");
    }

    /** (x, y)에 마우스가 있을 때 보일 툴팁 (점이 없으면 null). 테스트·확인용으로도 쓴다 */
    String tooltipAt(int x, int y) {
        int i = pointAt(x, y);
        return i < 0 ? null : tooltipFor(i);
    }

    /** 마우스 위치의 점이면 그 점의 툴팁 글, 아니면 null (null이면 ToolTipManager가 툴팁을 숨긴다) */
    @Override
    public String getToolTipText(MouseEvent e) {
        return tooltipAt(e.getX(), e.getY());
    }

    /** 툴팁을 마우스가 올라간 점의 오른쪽 아래 옆에 띄운다 (점이 아니면 기본 위치) */
    @Override
    public Point getToolTipLocation(MouseEvent e) {
        int i = pointAt(e.getX(), e.getY());
        if (i < 0) return null;
        int[][] pos = pointPositions();
        return new Point(pos[0][i] + 10, pos[1][i] + 10);
    }

    // ---- 마우스: 점 위에 올리면 강조 테두리 (툴팁 글은 getToolTipText가 정한다) ----

    @Override
    public void mouseMoved(MouseEvent e) {
        int i = pointAt(e.getX(), e.getY());
        if (i != hover) {
            hover = i;
            repaint();
        }
    }

    @Override
    public void mouseExited(MouseEvent e) {
        if (hover >= 0) {
            hover = -1;
            repaint();
        }
    }

    @Override public void mouseDragged(MouseEvent e) { mouseMoved(e); }
    @Override public void mouseClicked(MouseEvent e) { }
    @Override public void mousePressed(MouseEvent e) { }
    @Override public void mouseReleased(MouseEvent e) { }
    @Override public void mouseEntered(MouseEvent e) { }

    @Override
    protected void paintComponent(Graphics g0) {
        super.paintComponent(g0);
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        int w = getWidth() - PAD_L - PAD_R;
        int h = getHeight() - PAD_T - PAD_B;
        g.setColor(Color.DARK_GRAY);
        g.drawString(title, PAD_L, 16);
        g.drawLine(PAD_L, PAD_T, PAD_L, PAD_T + h);
        g.drawLine(PAD_L, PAD_T + h, PAD_L + w, PAD_T + h);
        if (points.isEmpty() || w <= 0 || h <= 0) {
            g.drawString("표시할 활력징후가 없습니다.", PAD_L + 12, PAD_T + h / 2);
            g.dispose();
            return;
        }
        double[] range = axisRange();
        double min = range[0];
        double max = range[1];
        if (Double.isNaN(tick)) {
            g.drawString(format(max), 4, PAD_T + 4);
            g.drawString(format(min), 4, PAD_T + h);
        } else {
            // 눈금: 옅은 가로선과 왼쪽 숫자
            for (double v = Math.ceil(min / tick) * tick; v <= max + 1e-9; v += tick) {
                int y = PAD_T + (int) Math.round(h * (max - v) / (max - min));
                g.setColor(new Color(0xE5E7EB));
                g.drawLine(PAD_L + 1, y, PAD_L + w, y);
                g.setColor(Color.DARK_GRAY);
                String s = format(v);
                g.drawString(s, PAD_L - 6 - g.getFontMetrics().stringWidth(s), y + 4);
            }
        }

        int n = points.size();
        int[][] pos = pointPositions();
        int[] xs = pos[0];
        int[] ys = pos[1];
        g.setColor(Color.LIGHT_GRAY);
        g.setStroke(new BasicStroke(1.5f));
        for (int i = 1; i < n; i++) g.drawLine(xs[i - 1], ys[i - 1], xs[i], ys[i]);
        for (int i = 0; i < n; i++) {
            ChartPoint p = points.get(i);
            g.setColor(p.fromCase() ? CASE_COLOR : STUDENT_COLOR);
            if (p.fromCase()) g.fillOval(xs[i] - 4, ys[i] - 4, 8, 8);
            else g.drawOval(xs[i] - 4, ys[i] - 4, 8, 8);
            if (i == hover) g.drawOval(xs[i] - 7, ys[i] - 7, 14, 14); // 마우스가 올라간 점
            g.setColor(Color.DARK_GRAY);
            g.drawString(p.time(), xs[i] - 14, PAD_T + h + 16);
        }
        // 값 글자 (점 색, 작은 글씨)
        Font base = g.getFont();
        g.setFont(valueFont());
        List<Rectangle> labels = valueLabelBounds();
        for (int i = 0; i < n; i++) {
            Rectangle r = labels.get(i);
            g.setColor(points.get(i).fromCase() ? CASE_COLOR : STUDENT_COLOR);
            g.drawString(format(points.get(i).value()), r.x, r.y + r.height);
        }
        g.setFont(base);
        g.dispose();
    }

    private static String format(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format("%.1f", v);
    }
}
