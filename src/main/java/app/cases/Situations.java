package app.cases;

import com.google.gson.Gson;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * AI 케이스 생성의 상황 유형 목록 (D41). 진단별 상황은 코드가 아니라 데이터 파일 {@code cases/situations.json}에 둔다.
 * 프로그램이 진단에 맞는 상황을 무작위로 고르고, 같은 사용자의 최근 상황은 피한다. '회복기'는 진단이 아니라 상황 유형이다.
 */
public final class Situations {

    /** 회복기 상황을 고르는 비율 (급성기 상황도 남아 있을 때) */
    public static final double RECOVERY_SHARE = 0.25;

    /** 데이터 파일 경로 (클래스패스) */
    public static final String RESOURCE = "/cases/situations.json";

    /**
     * 상황 유형 하나.
     *
     * @param id        유형 코드 (최근 유형 기억에 쓴다)
     * @param name      이름 (예: 환청에 반응하는 행동)
     * @param phase     시기 (회복기면 "회복기", 아니면 null)
     * @param diagnoses 이 상황을 쓰는 진단
     * @param scene     생성 지시에 넣는 장면 설명
     * @param shifts    이 상황을 둘 근무 (DAY·EVENING·NIGHT, 없으면 DAY·EVENING)
     */
    public record Situation(String id, String name, String phase, List<String> diagnoses, String scene, List<String> shifts) {
        /** 근무를 정하지 않은 상황이 쓰는 근무 */
        public static final List<String> DEFAULT_SHIFTS = List.of("DAY", "EVENING");

        public Situation {
            diagnoses = diagnoses == null ? List.of() : List.copyOf(diagnoses);
            shifts = shifts == null || shifts.isEmpty() ? DEFAULT_SHIFTS : List.copyOf(shifts);
        }

        /** 회복기 상황인지 */
        public boolean recovery() {
            return "회복기".equals(phase);
        }

        /** 이 진단에 쓸 수 있는지 */
        public boolean fits(String diagnosis) {
            return diagnoses.contains(diagnosis);
        }
    }

    private record FileBody(List<Situation> situations) {}

    private final List<Situation> all;

    public Situations(List<Situation> all) {
        this.all = List.copyOf(all);
    }

    /** 클래스패스의 데이터 파일을 읽는다. */
    public static Situations load() {
        try (InputStream in = Situations.class.getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("상황 유형 파일이 없습니다: " + RESOURCE);
            FileBody b = new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), FileBody.class);
            return new Situations(b == null || b.situations() == null ? List.of() : b.situations());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<Situation> all() {
        return all;
    }

    /** 이 진단에 쓸 수 있는 상황 목록 */
    public List<Situation> forDiagnosis(String diagnosis) {
        return all.stream().filter(s -> s.fits(diagnosis)).toList();
    }

    /** 코드로 찾기 */
    public Optional<Situation> byId(String id) {
        return all.stream().filter(s -> s.id().equals(id)).findFirst();
    }

    /**
     * 진단에 맞는 상황 하나를 무작위로 고른다. 최근 상황(recentIds)은 피하고, 모두 최근이면 그중에서 고른다.
     * 진단에 맞는 상황이 없으면 빈 값.
     */
    public Optional<Situation> pick(String diagnosis, Collection<String> recentIds, Random random) {
        return pick(diagnosis, recentIds, random, null);
    }

    /** 근무(shift, 예: EVENING)에 둘 수 있는 상황만 골라 같은 방식으로 고른다. shift가 null이면 모두. 맞는 것이 없으면 빈 값 */
    public Optional<Situation> pick(String diagnosis, Collection<String> recentIds, Random random, String shift) {
        List<Situation> fit = forDiagnosis(diagnosis).stream().filter(s -> shift == null || s.shifts().contains(shift)).toList();
        if (fit.isEmpty()) return Optional.empty();
        List<Situation> left = fit.stream().filter(s -> !recentIds.contains(s.id())).toList();
        List<Situation> from = left.isEmpty() ? fit : left;
        // 회복기 상황은 모든 진단에 붙어 있어 그냥 고르면 너무 자주 나온다. 급성기·회복기가 다 있으면 회복기는 RECOVERY_SHARE 비율로만 고른다
        List<Situation> acute = from.stream().filter(s -> !s.recovery()).toList();
        List<Situation> recovery = from.stream().filter(Situation::recovery).toList();
        if (!acute.isEmpty() && !recovery.isEmpty()) from = random.nextDouble() < RECOVERY_SHARE ? recovery : acute;
        return Optional.of(from.get(random.nextInt(from.size())));
    }
}
