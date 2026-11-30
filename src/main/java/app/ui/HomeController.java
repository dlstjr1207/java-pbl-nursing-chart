package app.ui;

import app.cases.CaseGenerator;
import app.cases.CaseLoadException;
import app.cases.CaseLoader;
import app.domain.PatientCase;

/**
 * 개인 메인 화면의 로직(Swing 비의존). 실습에 쓸 케이스를 고르고 실습을 시작한다.
 * 케이스 선택 순서: PC-01이 있으면 PC-01, 없으면 DEMO (D24·D25).
 * AI 생성은 T-31 전까지 비활성이며 이유를 문구로 돌려준다.
 */
public class HomeController {
    public static final String FIXED_ID = "PC-01";
    public static final String DEMO_ID = "demo";
    /** AI 생성 버튼이 꺼져 있을 때 보여 주는 이유 (T-31에서 키·허용 약물 상태로 교체). */
    public static final String AI_DISABLED_REASON = "AI 케이스 생성은 아직 준비 중입니다. 지금은 기본 케이스로 실습합니다.";

    private final AppState state;
    private final CaseLoader loader;
    /** AI 케이스 생성기 (없으면 생성 기능 없음). */
    private final CaseGenerator generator;
    /** '내가 만든 AI 환자' 저장소 (없으면 저장하지 않음, D40) */
    private final app.storage.GeneratedCaseStore store;
    /** 로그인한 사용자의 아이디 (로그인 전이면 null) */
    private final java.util.function.Supplier<String> loginId;
    /** 만든 시각 (테스트에서 고정) */
    private java.util.function.Supplier<java.time.LocalDateTime> clock = java.time.LocalDateTime::now;

    /** 목록 지우기 확인 문구 */
    public static String deleteConfirmText(app.storage.GeneratedCaseStore.Saved s) {
        return "'" + s.patientName() + " (" + s.caseId() + ")' AI 환자를 목록에서 지울까요?\n"
                + "이 환자 파일만 지웁니다. 이미 제출한 실습 기록은 그대로 남아 과거 기록에서 다시 볼 수 있습니다.";
    }
    /** 목록이 비었을 때 안내 */
    public static final String EMPTY_SAVED = "아직 만든 AI 환자가 없습니다. 'AI로 새 케이스 생성'으로 만들면 여기에 저장됩니다.";

    public HomeController(AppState state, CaseLoader loader) {
        this(state, loader, null);
    }

    public HomeController(AppState state, CaseLoader loader, CaseGenerator generator) {
        this(state, loader, generator, null, () -> null);
    }

    /** store·loginId: AI 생성 케이스를 사용자별로 저장해 다시 열 수 있게 한다 (D40). */
    public HomeController(AppState state, CaseLoader loader, CaseGenerator generator,
                          app.storage.GeneratedCaseStore store, java.util.function.Supplier<String> loginId) {
        this.state = state;
        this.loader = loader;
        this.generator = generator;
        this.store = store;
        this.loginId = loginId;
    }

    /** 만든 시각을 정한다 (테스트용). */
    public void setClock(java.util.function.Supplier<java.time.LocalDateTime> clock) { this.clock = clock; }

    /** AI 생성 버튼을 켤 수 있는지 (키와 허용 약물 목록이 모두 있을 때). */
    public boolean aiGenerationAvailable() { return generator != null && generator.available(); }

    /** AI 생성을 쓸 수 없는 이유 (사용 가능하면 빈 문자열). */
    public String aiGenerationReason() {
        if (aiGenerationAvailable()) return "";
        return generator == null ? AI_DISABLED_REASON : generator.unavailableReason();
    }

    /**
     * AI로 새 케이스를 만든다(백그라운드 스레드에서 실행, 화면 상태는 바꾸지 않음).
     * 생성에 실패하면 기본 케이스(PC-01, 없으면 DEMO)가 결과에 들어 있다.
     *
     * @throws CaseLoadException 기본 케이스 파일도 읽지 못할 때
     */
    public CaseGenerator.Result generateCase() {
        return generateCase(n -> { });
    }

    /** 케이스를 만들며 몇 번째 시도인지 알린다 (화면의 "생성 중 (n/5)"). */
    public CaseGenerator.Result generateCase(java.util.function.IntConsumer onAttempt) {
        if (generator == null) throw new IllegalStateException(AI_DISABLED_REASON);
        return generator.generate(onAttempt);
    }

    /** 생성 진행 문구: "AI가 새 케이스를 만드는 중입니다 · 생성 중 (2/5)" */
    public String generatingText(int attempt) {
        int max = generator == null ? CaseGenerator.DEFAULT_MAX_ATTEMPTS : generator.maxAttempts();
        return "AI가 새 케이스를 만드는 중입니다 · 생성 중 (" + attempt + "/" + max + ")";
    }

    /** 생성 결과로 실습을 시작한다(화면 스레드). 돌려주는 문구는 화면 안내(성공이면 null). */
    public String applyGenerated(CaseGenerator.Result r) {
        // 검사기를 통과한 AI 케이스만 저장한다. 실패해 PC-01로 돌아간 경우는 저장하지 않는다 (D40)
        boolean saved = false;
        if (r.generated() && store != null) {
            try {
                saved = store.save(loginId.get(), r.patientCase(), clock.get());
            } catch (RuntimeException e) {
                saved = false; // 저장에 실패해도 실습은 시작한다
            }
        }
        state.startPractice(r.patientCase(), saved);
        if (r.generated() && store != null && !saved) return "AI 환자를 목록에 저장하지 못했습니다. 이 실습을 마치면 다시 열 수 없습니다.";
        return r.generated() ? null : r.message();
    }

    /** AI 환자 실습에서 돌아왔을 때 보일 안내 (없으면 null) */
    public String takeHomeNotice() { return state.takeHomeNotice(); }

    /** 로그인한 사용자가 만든 AI 환자 목록 (최근 것이 위). 저장소가 없거나 로그인 전이면 빈 목록. */
    public java.util.List<app.storage.GeneratedCaseStore.Saved> savedCases() {
        String id = loginId.get();
        if (store == null || id == null) return java.util.List.of();
        try {
            return store.list(id);
        } catch (RuntimeException e) {
            return java.util.List.of();
        }
    }

    /** 목록 한 줄: "임서진 · 조현정동장애 · GEN-20261127-0224 · 2026-11-27 02:24 만듦" */
    public static String savedLine(app.storage.GeneratedCaseStore.Saved s) {
        String when = s.createdAt() == null ? "-"
                : s.createdAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        return s.patientName() + " · " + s.diagnosis() + " · " + s.caseId() + " · " + when + " 만듦";
    }

    /** 목록에서 고른 AI 환자로 새 실습을 시작한다. 파일이 없으면 오류 문구, 성공이면 null. */
    public String startSaved(String caseId) {
        String id = loginId.get();
        if (store == null || id == null) return "로그인한 뒤 다시 여세요.";
        var found = store.find(id, caseId);
        if (found.isEmpty()) return "이 AI 환자 파일을 찾지 못했습니다: " + caseId;
        state.startPractice(found.get().patientCase(), true);
        return null;
    }

    /** 목록에서 AI 환자 파일을 지운다 (실습 기록은 그대로). 지웠으면 true. */
    public boolean deleteSaved(String caseId) {
        String id = loginId.get();
        return store != null && id != null && store.delete(id, caseId);
    }

    /**
     * AI로 새 케이스를 만들어 바로 실습을 시작한다(테스트·동기 실행용).
     * 생성에 실패하면 기본 케이스(PC-01, 없으면 DEMO)로 시작한다. 케이스를 못 읽으면 오류 문구를 돌려준다.
     */
    public String startGeneratedPractice() {
        if (generator == null) return AI_DISABLED_REASON;
        try {
            return applyGenerated(generateCase());
        } catch (CaseLoadException e) {
            return "케이스를 불러오지 못했습니다: " + e.getMessage();
        }
    }

    /** 기본 실습 케이스 ID. PC-01이 있으면 PC-01, 없으면 DEMO. */
    public String defaultCaseId() { return loader.exists(FIXED_ID) ? FIXED_ID : DEMO_ID; }

    /** 기본 케이스 안내 문구 (화면 표시용). */
    public String defaultCaseDescription() {
        return FIXED_ID.equals(defaultCaseId())
                ? "기본 케이스 PC-01로 실습합니다."
                : "PC-01이 아직 없어 DEMO 케이스(화면 확인용, 실제 케이스 아님)로 실습합니다.";
    }

    /**
     * 기본 케이스로 실습을 시작한다. 성공하면 null, 케이스를 읽지 못하면 사용자에게 보일 오류 문구.
     * 실패하면 화면 상태는 바뀌지 않는다.
     */
    public String startDefaultPractice() {
        try {
            state.startPractice(loader.load(defaultCaseId()));
            return null;
        } catch (CaseLoadException e) {
            return "케이스를 불러오지 못했습니다: " + e.getMessage();
        }
    }

    /** 이미 읽은 케이스로 실습을 시작한다 (테스트·후속 작업용). */
    public void startPractice(PatientCase patientCase) { state.startPractice(patientCase); }
}
