package app.storage;

import app.domain.CaseSource;
import app.domain.PatientCase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * "내가 만든 AI 환자" 저장소 (D40). AI 생성에 성공한(검사기 통과) 케이스를 사용자별 폴더에 파일로 둔다.
 * 경로: &lt;기본 폴더&gt;/&lt;로그인ID&gt;/&lt;케이스ID&gt;.json (기본 폴더는 ~/.nursing-chart-trainer/generated).
 * DB 모드에서도 같은 파일 방식을 쓴다(새 표 없음). 다른 사용자의 폴더는 읽지 않는다.
 * 지우기는 이 파일만 지우며, 이미 제출한 실습 기록(케이스 원문을 따로 갖고 있음)은 그대로 남는다.
 */
public class GeneratedCaseStore {
    /** 기본 폴더 이름 (데이터 폴더 아래) */
    public static final String DIR_NAME = "generated";
    /** 폴더·파일 이름으로 쓸 수 있는 글자 (경로 밖으로 나가지 않게) */
    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /**
     * 저장한 AI 환자 한 명. 목록에는 이름·진단·케이스ID·만든 시각을 보인다.
     *
     * @param situationId 생성할 때 고른 상황 유형 (D41, 예전 파일은 null)
     * @param started     실습을 시작했는지 (미리 만든 환자는 처음에 false, 예전 파일은 true)
     */
    public record Saved(String caseId, String patientName, String diagnosis, LocalDateTime createdAt, PatientCase patientCase,
                        String situationId, boolean started) {}

    /** 파일 내용: 만든 시각, 케이스 원문, 상황 유형, 시작 여부(없으면 시작한 것으로 본다) */
    private record FileBody(LocalDateTime createdAt, PatientCase patientCase, String situationId, Boolean started) {}

    private final Path baseDir;

    public GeneratedCaseStore(Path baseDir) {
        this.baseDir = baseDir;
    }

    /** 폴더 이름으로 쓸 수 있는 로그인ID·케이스ID인지 */
    static boolean safe(String s) {
        return s != null && SAFE.matcher(s).matches();
    }

    private Path dir(String loginId) {
        return baseDir.resolve(loginId);
    }

    /**
     * AI 생성 케이스를 저장한다. AI 생성 케이스가 아니거나(PC-01로 돌아간 경우 등) ID가 이상하면 저장하지 않고 false.
     */
    public boolean save(String loginId, PatientCase c, LocalDateTime createdAt) {
        return save(loginId, c, createdAt, null, true);
    }

    /**
     * 상황 유형과 시작 여부를 함께 저장한다 (D41). 미리 만든 환자는 started=false로 저장해 두었다가 열 때 true로 바꾼다.
     */
    public boolean save(String loginId, PatientCase c, LocalDateTime createdAt, String situationId, boolean started) {
        if (c == null || c.source() != CaseSource.AI_GENERATED || !safe(loginId) || !safe(c.id())) return false;
        JsonFileStore.write(dir(loginId).resolve(c.id() + ".json"), new FileBody(createdAt, c, situationId, started));
        return true;
    }

    /** 실습을 시작한 것으로 표시한다 (미리 만든 환자를 열었을 때). 파일이 없으면 false. */
    public boolean markStarted(String loginId, String caseId) {
        if (!safe(loginId) || !safe(caseId)) return false;
        Path f = dir(loginId).resolve(caseId + ".json");
        try {
            FileBody b = JsonFileStore.read(f, FileBody.class);
            if (b == null || b.patientCase() == null) return false;
            if (!Boolean.FALSE.equals(b.started())) return true;
            JsonFileStore.write(f, new FileBody(b.createdAt(), b.patientCase(), b.situationId(), true));
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** 아직 시작하지 않은(미리 만든) AI 환자 중 가장 최근 것 */
    public Optional<Saved> firstUnstarted(String loginId) {
        return list(loginId).stream().filter(s -> !s.started()).findFirst();
    }

    /** 같은 사용자의 최근 n명 (상황 유형 회피·반복 검사용, 최근 것이 앞) */
    public List<Saved> recent(String loginId, int n) {
        return list(loginId).stream().limit(n).toList();
    }

    /** 이 사용자가 만든 AI 환자 목록 (최근 것이 위). 읽지 못하는 파일은 건너뛴다. */
    public List<Saved> list(String loginId) {
        List<Saved> out = new ArrayList<>();
        if (!safe(loginId) || !Files.isDirectory(dir(loginId))) return out;
        try (Stream<Path> files = Files.list(dir(loginId))) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
                read(f).ifPresent(out::add);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("내가 만든 AI 환자 목록을 읽지 못했습니다: " + dir(loginId), e);
        }
        out.sort(Comparator.comparing(Saved::createdAt, Comparator.nullsLast(Comparator.reverseOrder()))
                .thenComparing(Saved::caseId, Comparator.reverseOrder()));
        return out;
    }

    /** 저장한 AI 환자 하나 (없으면 빈 값) */
    public Optional<Saved> find(String loginId, String caseId) {
        if (!safe(loginId) || !safe(caseId)) return Optional.empty();
        return read(dir(loginId).resolve(caseId + ".json"));
    }

    /** 저장되어 있는지 */
    public boolean contains(String loginId, String caseId) {
        return safe(loginId) && safe(caseId) && Files.isRegularFile(dir(loginId).resolve(caseId + ".json"));
    }

    /** 저장한 AI 환자 파일을 지운다. 지웠으면 true. 실습 기록은 건드리지 않는다. */
    public boolean delete(String loginId, String caseId) {
        if (!safe(loginId) || !safe(caseId)) return false;
        try {
            return Files.deleteIfExists(dir(loginId).resolve(caseId + ".json"));
        } catch (IOException e) {
            throw new UncheckedIOException("AI 환자 파일을 지우지 못했습니다: " + caseId, e);
        }
    }

    private Optional<Saved> read(Path f) {
        try {
            FileBody b = JsonFileStore.read(f, FileBody.class);
            if (b == null || b.patientCase() == null || b.patientCase().source() != CaseSource.AI_GENERATED) return Optional.empty();
            PatientCase c = app.ai.AiText.cleanCase(b.patientCase()); // 보일 때만 LaTeX·마크다운 표시를 뗀다 (D41)
            String name = c.patient() == null ? "-" : c.patient().name();
            String dx = c.patient() == null ? "-" : c.patient().diagnosis();
            return Optional.of(new Saved(c.id(), name, dx, b.createdAt(), c, b.situationId(), !Boolean.FALSE.equals(b.started())));
        } catch (RuntimeException e) {
            return Optional.empty(); // 깨진 파일은 목록에서 뺀다
        }
    }
}
