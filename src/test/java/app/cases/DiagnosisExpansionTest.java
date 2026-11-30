package app.cases;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import app.ai.AiClient;
import app.domain.DomainJson;
import app.domain.Medication;
import app.domain.OrderType;
import app.domain.Patient;
import app.domain.PatientCase;
import app.domain.RawNote;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** D43: 진단 확장 (진단 데이터, 진단별 약·용량, 노인주의, 관찰 중심 틀). 실제 AI는 부르지 않는다. */
class DiagnosisExpansionTest {

    private static final AllowedDrugs ALLOWED = AllowedDrugs.load();
    private static final Diagnoses DX = Diagnoses.load();
    private static final CaseValidator V = new CaseValidator(ALLOWED);
    private static final PatientCase PC01 = new CaseLoader().load("PC-01");

    @Test
    void 진단마다_쓸_약은_허용_약물에_있고_진단별_용량은_약의_허가_범위_안이다() {
        assertEquals(11, DX.all().size());
        assertEquals(10, DX.names().size()); // 알코올 사용장애는 데이터만 두고 생성에서 뺌
        for (var d : DX.all()) {
            assertFalse(d.regular().isEmpty(), d.name());
            for (String n : d.drugNames()) assertTrue(ALLOWED.find(n).isPresent(), d.name() + " " + n);
            for (var r : d.regular()) {
                AllowedDrug a = ALLOWED.find(r.drug()).orElseThrow();
                if (r.minDailyDose() != null && a.minDailyDose() != null) assertTrue(r.minDailyDose() >= a.minDailyDose(), r.drug());
                if (r.maxDailyDose() != null && a.maxDailyDose() != null) assertTrue(r.maxDailyDose() <= a.maxDailyDose(), r.drug());
            }
            assertFalse(Situations.load().forDiagnosis(d.name()).isEmpty(), d.name() + "에 상황 유형이 없음");
            assertTrue(d.minAge() >= 20 && d.maxAge() <= 90 && d.minAge() < d.maxAge(), d.name());
            // 화면과 케이스에는 지금 이름만: 옛 이름은 aliases에만
            assertFalse(List.of("정신분열병", "강박반응성 질환", "신경성 식욕과항진증").contains(d.name()));
        }
    }

    @Test
    void 체중_기준_용량_약과_찾지_못한_약은_넣지_않고_새_약은_근거표에_있다() throws Exception {
        for (String n : List.of("Divalproex", "Methylphenidate", "Acamprosate", "Fluvoxamine")) {
            assertTrue(ALLOWED.find(n).isEmpty(), n);
        }
        String evidence = Files.readString(Path.of("docs", "근거표.md"));
        for (AllowedDrug a : ALLOWED.all()) {
            assertTrue(evidence.contains("| " + a.evidenceId() + " |"), a.name() + " " + a.evidenceId());
        }
        // 노인주의 (DUR, D42 조사)
        for (String n : List.of("Risperidone", "Quetiapine", "Alprazolam", "Diazepam", "Chlordiazepoxide", "Lorazepam")) {
            assertTrue(ALLOWED.find(n).orElseThrow().forElderlyCaution(), n);
        }
        for (String n : List.of("Donepezil", "Rivastigmine", "Memantine")) assertFalse(ALLOWED.find(n).orElseThrow().forElderlyCaution(), n);
    }

    @Test
    void 섭식장애와_ADHD는_약_1종이고_관찰_중심_틀이다() {
        var b = DX.find("신경성 폭식증").orElseThrow();
        assertEquals(List.of("Fluoxetine"), b.drugNames());
        assertTrue(b.observation());
        assertEquals(1, DX.find("주의력결핍과잉행동장애").orElseThrow().drugNames().size());
        var dem = DX.find("알츠하이머병 치매").orElseThrow();
        assertEquals(65, dem.minAge());
        assertTrue(dem.prn().isEmpty());
        for (String n : dem.drugNames()) assertFalse(ALLOWED.find(n).orElseThrow().forElderlyCaution(), n);
    }

    @Test
    void 옛_이름과_다른_표기는_같은_질환이고_케이스에는_지금_이름으로_쓴다() {
        assertEquals("조현병", DX.currentName("정신분열병"));
        assertEquals("강박장애", DX.currentName("강박반응성 질환"));
        assertEquals("신경성 폭식증", DX.currentName("신경성 식욕과항진증"));
        assertEquals("모르는 진단", DX.currentName("모르는 진단"));
        CaseGenerator g = new CaseGenerator(new AiClient(CaseGeneratorTest.ON, new CaseGeneratorTest.Fake()), V, new CaseLoader(), 1);
        PatientCase c = withDiagnosis(PC01, "정신분열병");
        assertEquals("조현병", g.withCurrentDiagnosis(c).patient().diagnosis());
    }

    @Test
    void PC01은_진단_검사를_통과한다() {
        assertEquals(List.of(), V.checkDiagnosis(PC01, DX));
    }

    @Test
    void 진단에_맞지_않는_약과_진단별_용량_밖과_부가요법_조건을_거부한다() {
        // 조현병에 리튬(허가 안 됨)
        PatientCase a = withOrders(withDiagnosis(PC01, "조현병"), List.of(
                reg("Lithium carbonate", "300", "08:30", "12:30", "18:30"), prn("Lorazepam", "1")));
        assertTrue(V.checkDiagnosis(a, DX).stream().anyMatch(x -> x.contains("조현병에 허가된 정규약이 아님")), V.checkDiagnosis(a, DX).toString());
        // 양극성 쿠에티아핀 1일 100mg (진단 허가 200~800 밖)
        PatientCase b = withOrders(withDiagnosis(PC01, "양극성 장애"), List.of(reg("Quetiapine", "50", "08:30", "20:30"), prn("Lorazepam", "1")));
        assertTrue(V.checkDiagnosis(b, DX).stream().anyMatch(x -> x.contains("허가 용량(200~800mg/일) 밖")), V.checkDiagnosis(b, DX).toString());
        // 양극성 리스페리돈 단독 (부가요법)
        PatientCase r = withOrders(withDiagnosis(PC01, "양극성 장애"), List.of(reg("Risperidone", "2", "08:30", "20:30"), prn("Lorazepam", "1")));
        assertTrue(V.checkDiagnosis(r, DX).stream().anyMatch(x -> x.contains("Lithium 정규 처방과 함께")), V.checkDiagnosis(r, DX).toString());
        PatientCase r2 = withOrders(withDiagnosis(PC01, "양극성 장애"), List.of(reg("Risperidone", "2", "08:30", "20:30"),
                reg("Lithium carbonate", "300", "08:30", "12:30", "18:30"), prn("Lorazepam", "1")));
        assertTrue(V.checkDiagnosis(r2, DX).stream().noneMatch(x -> x.contains("부가요법")), V.checkDiagnosis(r2, DX).toString());
        // 목록에 없는 진단
        assertTrue(V.checkDiagnosis(withDiagnosis(PC01, "공황장애"), DX).get(0).contains("진단 목록에 없음"));
    }

    @Test
    void 육십오세_이상에게_노인주의_약을_쓰면_거부하고_치매는_PRN을_두지_않는다() {
        PatientCase dem = withOrders(withAge(withDiagnosis(PC01, "알츠하이머병 치매"), 78), List.of(reg("Donepezil", "5", "21:00"), prn("Lorazepam", "1")));
        List<String> p = V.checkDiagnosis(dem, DX);
        assertTrue(p.stream().anyMatch(x -> x.contains("Lorazepam은(는) DUR 노인주의 약이라 65세 이상")), p.toString());
        assertTrue(p.stream().anyMatch(x -> x.contains("PRN 약이 아님") && x.contains("관찰 중심 틀")), p.toString());
        PatientCase young = withOrders(withAge(withDiagnosis(PC01, "알츠하이머병 치매"), 50), List.of(reg("Donepezil", "5", "21:00")));
        assertTrue(V.checkDiagnosis(young, DX).stream().anyMatch(x -> x.contains("나이 범위(65~90세) 밖")));
    }

    @Test
    void 관찰_중심_틀은_정답_투약이_정규_처방의_투약_시각이어야_한다() {
        PatientCase base = withOrders(withDiagnosis(PC01, "주요우울장애"), List.of(reg("Sertraline", "50", "08:30")));
        var key = new app.domain.AnswerKey(PC01.answerKey().observationElements(),
                List.of("약명=Sertraline|설트랄린", "용량=50", "단위=mg", "경로=PO|경구", "시각=08:30"), PC01.answerKey().sbarElements());
        PatientCase ok = withKey(base, key);
        assertTrue(V.checkDiagnosis(ok, DX).stream().noneMatch(x -> x.contains("관찰 중심 틀")), V.checkDiagnosis(ok, DX).toString());
        var badKey = new app.domain.AnswerKey(key.observationElements(),
                List.of("약명=Sertraline|설트랄린", "용량=50", "단위=mg", "경로=PO|경구", "시각=09:10"), key.sbarElements());
        assertTrue(V.checkDiagnosis(withKey(base, badKey), DX).stream().anyMatch(x -> x.contains("정답 투약 시각(09:10)")));
    }

    @Test
    void 관찰_중심_틀은_정규_투약_메모가_투약_자리에_온다() {
        List<RawNote> notes = new ArrayList<>();
        for (RawNote n : PC01.rawNotes()) notes.add(RawNote.PRN.equals(n.kind()) ? n.withKind(RawNote.MED) : n);
        PatientCase c = withNotes(PC01, notes);
        List<String> p = V.check(c);
        assertTrue(p.stream().noneMatch(x -> x.contains("메모가 없음") || x.contains("알 수 없음")), p.toString());
        assertEquals("정규 투약", RawNote.KIND_NAMES.get(RawNote.MED));
    }

    @Test
    void 조건에는_진단_나이_범위와_그_진단의_약만_들어가고_관찰_중심이면_투약_시각을_준다() {
        boolean sawObservation = false, sawPrn = false;
        for (long seed = 0; seed < 40; seed++) {
            CaseGenerator g = new CaseGenerator(new AiClient(CaseGeneratorTest.ON, new CaseGeneratorTest.Fake()), V, new CaseLoader(), 1, new Random(seed));
            String c = g.conditions();
            var m = java.util.regex.Pattern.compile("나이 (\\d+)세, .*진단 ([^.]+)\\.").matcher(c);
            assertTrue(m.find(), c);
            var dx = DX.find(m.group(2)).orElseThrow();
            int age = Integer.parseInt(m.group(1));
            assertTrue(age >= dx.minAge() && age <= dx.maxAge(), age + " " + dx.name());
            List<String> sent = g.drugsForPlan().stream().map(AllowedDrug::name).toList();
            assertEquals(new java.util.HashSet<>(dx.drugNames()), new java.util.HashSet<>(sent), dx.name());
            if (dx.observation()) {
                sawObservation = true;
                assertTrue(c.contains("사건 틀: 관찰 중심(정규 투약)"), c);
                assertTrue(c.contains("MED(정규 투약)"), c);
                assertTrue(c.contains("PRN 처방은 두지 않는다"), c);
            } else {
                sawPrn = true;
                assertFalse(c.contains("관찰 중심(정규 투약)"), c);
            }
        }
        assertTrue(sawObservation && sawPrn);
    }

    @Test
    void R_행_시각에_붙은_다음날_같은_말은_형식으로_떼고_정답_키도_맞춘다() {
        var row = new com.google.gson.JsonObject();
        row.addProperty("time", "다음날 8:30");
        GeneratedCaseJson.tidyTime(row);
        assertEquals("08:30", row.get("time").getAsString());
        row.addProperty("time", "08:30, 12:30");
        GeneratedCaseJson.tidyTime(row);
        assertEquals("08:30, 12:30", row.get("time").getAsString()); // 시각이 둘이면 그대로 (검사기가 알림)
        assertEquals("08:30", CaseGenerator.ending("다음날 08:30", "다음근무08:30설트랄린투약"));
        assertEquals("08:30 설트랄린", CaseGenerator.ending("다음 날 08:30 설트랄린", "08:30설트랄린"));
    }

    @Test
    void R_행은_다음_근무_시간_안의_시각만_쓰고_다음_날_같은_시각은_거부한다() {
        // v0.1.7: Day 근무의 하루 1번 08:30 약의 다음 투약(다음 날 08:30)은 다음 근무 시간(15:30~23:30) 밖이라 거부
        var m = PC01.modelAnswer();
        var sb = new app.domain.SbarReport(m.sbarReport().situation(), m.sbarReport().background(), m.sbarReport().assessment(),
                List.of(new app.domain.SbarRecommendation("08:30", "설트랄린 투약"), new app.domain.SbarRecommendation("16:00", "관찰")));
        var m2 = new app.domain.ModelAnswer(m.observation(), m.medication(), m.sbar(), m.observationRecord(), m.medicationRecord(), sb);
        PatientCase obs = withModel(withOrders(withDiagnosis(PC01, "주요우울장애"), List.of(reg("Sertraline", "50", "08:30"))), m2);
        assertTrue(V.check(obs).stream().anyMatch(x -> x.startsWith("SBAR R 행 시각 08:30")), V.check(obs).toString());
        assertTrue(V.check(obs).stream().noneMatch(x -> x.startsWith("SBAR R 행 시각 16:00")), V.check(obs).toString());
        // 다음 근무 시간에 정규 투약이 없으면 R의 '다음 시각 정규 투약' 요소를 요구하지 않는다
        assertTrue(V.check(obs).stream().noneMatch(x -> x.contains("다음 시각 정규 투약")), V.check(obs).toString());
    }

    @Test
    void 알코올_사용장애는_생성_목록에서_빼되_데이터와_진단_검사는_남긴다() {
        assertFalse(DX.names().contains("알코올 사용장애"));
        assertFalse(CaseGenerator.DIAGNOSES.contains("알코올 사용장애"));
        assertTrue(DX.find("알코올 의존").isPresent());
        assertTrue(ALLOWED.find("Naltrexone").isPresent());
        PatientCase c = withOrders(withDiagnosis(PC01, "알코올 사용장애"), List.of(reg("Naltrexone", "50", "08:30")));
        assertTrue(V.checkDiagnosis(c, DX).stream().noneMatch(x -> x.contains("진단 목록에 없음")));
    }

    @Test
    void 허가_용법의_투약_시각_조건을_검사한다() {
        // 도네페질 1일 1회 취침 전 (21:00~22:30)
        assertTrue(orderProblems(reg("Donepezil", "5", "16:30")).stream().anyMatch(x -> x.contains("'취침 전'의 취침 전 시간대(21:00~22:30) 밖")));
        assertEquals(List.of(), timeProblems(orderProblems(reg("Donepezil", "5", "21:30"))));
        // 리바스티그민 1일 2회 아침·저녁 식사와 함께
        assertEquals(List.of(), timeProblems(orderProblems(reg("Rivastigmine", "1.5", "08:00", "18:00"))));
        assertTrue(orderProblems(reg("Rivastigmine", "1.5", "08:00", "21:00")).stream().anyMatch(x -> x.contains("저녁 식사 시간대(17:00~19:30) 밖")));
        // 플루옥세틴: 20mg까지 오전 1회, 넘으면 1일 2회 아침·정오
        assertEquals(List.of(), timeProblems(orderProblems(reg("Fluoxetine", "20", "09:00"))));
        assertTrue(orderProblems(reg("Fluoxetine", "60", "09:00")).stream().anyMatch(x -> x.contains("허가 용법의 투약 횟수·시각과 다름")));
        assertEquals(List.of(), timeProblems(orderProblems(reg("Fluoxetine", "30", "08:00", "12:00"))));
        // 파록세틴 아침 식사 중, 아토목세틴 오전
        assertTrue(orderProblems(reg("Paroxetine", "20", "19:00")).stream().anyMatch(x -> x.contains("아침 식사 시간대(06:30~09:00) 밖")));
        assertTrue(orderProblems(reg("Atomoxetine", "40", "15:00")).stream().anyMatch(x -> x.contains("오전 시간대(06:30~12:00) 밖")));
        // 시각 조건이 없는 약은 보지 않는다
        assertEquals(List.of(), timeProblems(orderProblems(reg("Sertraline", "50", "19:00"))));
        assertEquals(List.of(), V.check(PC01));
    }

    @Test
    void 관찰_중심_틀은_약의_허가_시간대_안에서_투약_시각을_정하고_사건은_그_30_60분_전이다() {
        Diagnoses only = new Diagnoses(List.of(DX.find("알츠하이머병 치매").orElseThrow()));
        for (long seed = 0; seed < 60; seed++) {
            CaseGenerator g = new CaseGenerator(new AiClient(CaseGeneratorTest.ON, new CaseGeneratorTest.Fake()), V, new CaseLoader(), 1, new Random(seed))
                    .withDiagnoses(only);
            String c = g.conditions();
            var plan = g.plannedMed();
            int med = DoseWindows.minutes(plan.medTime()), event = DoseWindows.minutes(plan.eventTime());
            assertTrue(med - event >= 30 && med - event <= 60, plan.toString());
            assertTrue(c.contains("사건 시각 " + plan.eventTime()), c);
            assertTrue(c.contains("정규약: " + plan.drug()), c);
            if (plan.drug().equals("Donepezil")) {
                assertTrue(med >= 21 * 60 && med <= 22 * 60 + 30, plan.toString());
                assertEquals(app.domain.Shift.EVENING, plan.shift());
                assertTrue(c.contains("Evening 근무"), c);
            }
            if (plan.drug().equals("Rivastigmine")) {
                assertTrue(DoseWindows.get("BREAKFAST").contains(med) || DoseWindows.get("DINNER").contains(med), plan.toString());
                assertEquals(2, plan.times());
            }
        }
        // 폭식증(플루옥세틴 1일 60mg)은 1일 2회 아침·정오
        Diagnoses bul = new Diagnoses(List.of(DX.find("신경성 폭식증").orElseThrow()));
        CaseGenerator g = new CaseGenerator(new AiClient(CaseGeneratorTest.ON, new CaseGeneratorTest.Fake()), V, new CaseLoader(), 1, new Random(3))
                .withDiagnoses(bul);
        String c = g.conditions();
        assertEquals(2, g.plannedMed().times(), c);
        assertTrue(c.contains("20mg 넘으면 1일 2회 아침·정오"), c);
    }

    @Test
    void 관찰_중심_틀은_정규약을_하나만_둔다() {
        // 실제 생성(2026-11-30)에서 리바스티그민과 도네페질을 함께 처방한 치매 환자가 나와 막는다
        PatientCase two = withOrders(withAge(withDiagnosis(PC01, "알츠하이머병 치매"), 80),
                List.of(reg("Rivastigmine", "1.5", "08:40", "18:40"), reg("Donepezil", "5", "21:30")));
        assertTrue(V.checkDiagnosis(two, DX).stream().anyMatch(x -> x.contains("정규약을 1개만")), V.checkDiagnosis(two, DX).toString());
        PatientCase one = withOrders(withAge(withDiagnosis(PC01, "알츠하이머병 치매"), 80), List.of(reg("Donepezil", "5", "21:30")));
        assertTrue(V.checkDiagnosis(one, DX).stream().noneMatch(x -> x.contains("정규약을 1개만")));
    }

    /** 관찰 중심 틀 합성 케이스: PRN 메모 → 정규 투약(MED) 메모, PRN 처방 없이 Sertraline 08:30만 (Day 근무라 다음 근무에 정규 투약 없음) */
    private static PatientCase observationCase(List<String> assessment, List<String> recommendation) {
        List<RawNote> notes = new ArrayList<>();
        for (RawNote n : PC01.rawNotes()) notes.add(RawNote.PRN.equals(n.kind()) ? n.withKind(RawNote.MED) : n);
        var s = PC01.answerKey().sbarElements();
        var key = new app.domain.AnswerKey(PC01.answerKey().observationElements(), PC01.answerKey().medicationElements(),
                new app.domain.SbarElements(s.situation(), s.background(), assessment, recommendation));
        return withKey(withNotes(withOrders(withDiagnosis(PC01, "주요우울장애"), List.of(reg("Sertraline", "50", "08:30"))), notes), key);
    }

    @Test
    void 관찰_중심_틀은_시각이_적힌_재관찰도_A_재평가_요소로_인정한다() {
        PatientCase timed = observationCase(List.of("재관찰=10:00&재평가", "재평가 뒤 상태=쉬는"), List.of("16:00 관찰=관찰"));
        assertTrue(CaseValidator.observationFrame(timed));
        assertTrue(V.check(timed).stream().noneMatch(x -> x.contains("SBAR A 요소에")), V.check(timed).toString());
        PatientCase none = observationCase(List.of("재평가 뒤 상태=쉬는", "자리=의자"), List.of("16:00 관찰=관찰"));
        assertTrue(V.check(none).stream().anyMatch(x -> x.contains("재관찰 시각(HH:mm)")), V.check(none).toString());
        // PRN 틀(PC-01)은 그대로 재평가 수치를 요구한다
        assertFalse(CaseValidator.observationFrame(PC01));
    }

    @Test
    void 다음_근무에_정규_투약이_없으면_R_요소는_시각이_있는_관찰_계획_1개로도_된다() {
        PatientCase one = observationCase(List.of("재관찰=10:00&재평가", "재평가 뒤 상태=쉬는"), List.of("16:00 관찰=관찰"));
        assertTrue(V.check(one).stream().noneMatch(x -> x.contains("recommendation(R) 요소가")), V.check(one).toString());
        PatientCase noTime = observationCase(List.of("재관찰=10:00&재평가", "재평가 뒤 상태=쉬는"), List.of("다음 근무 관찰=관찰"));
        assertTrue(V.check(noTime).stream().anyMatch(x -> x.contains("시각(HH:mm)이 든 관찰 계획이 없음")), V.check(noTime).toString());
        // 다음 근무에 정규 투약(PC-01 리튬 18:30)이 있으면 2개 이상 그대로
        var s = PC01.answerKey().sbarElements();
        PatientCase pc = withKey(PC01, new app.domain.AnswerKey(PC01.answerKey().observationElements(), PC01.answerKey().medicationElements(),
                new app.domain.SbarElements(s.situation(), s.background(), s.assessment(), List.of(s.recommendation().get(0)))));
        assertTrue(V.check(pc).stream().anyMatch(x -> x.contains("recommendation(R) 요소가 1개뿐임")), V.check(pc).toString());
    }

    @Test
    void 관찰_중심_틀의_A에_숫자_요소가_없으면_재확인_메모_시각으로_채운다() {
        PatientCase none = observationCase(List.of("재평가 뒤 상태=쉬는", "자리=의자"), List.of("16:00 관찰=관찰"));
        PatientCase fixed = CaseGenerator.repairSbarKey(none);
        assertTrue(fixed.answerKey().sbarElements().assessment().contains("재관찰 시각=10:00"), fixed.answerKey().sbarElements().toString());
        assertTrue(fixed.modelAnswer().sbarReport().assessment().contains("10:00"), fixed.modelAnswer().sbarReport().assessment());
        assertTrue(V.check(fixed).stream().noneMatch(x -> x.contains("SBAR A 요소에")), V.check(fixed).toString());
        // PRN 틀(PC-01)은 바꾸지 않는다
        assertEquals(PC01.answerKey(), CaseGenerator.repairSbarKey(PC01).answerKey());
    }

    @Test
    void 견본_자리_표시를_없음으로_채운_R_요소는_뺀다() {
        PatientCase c = observationCase(List.of("재관찰=10:00&재평가", "재평가 뒤 상태=쉬는"), List.of("HH:mm 정규 투약=없음", "18:30 관찰=18:30&관찰"));
        PatientCase fixed = CaseGenerator.repairSbarKey(c);
        assertEquals(List.of("18:30 관찰=18:30&관찰"), fixed.answerKey().sbarElements().recommendation());
        assertTrue(V.check(fixed).stream().noneMatch(x -> x.contains("SBAR R")), V.check(fixed).toString());
        assertFalse(CaseGenerator.emptyElement("16:00 관찰=관찰"));
        assertTrue(CaseGenerator.emptyElement("다음 투약=해당 없음"));
    }

    @Test
    void 다음_근무_정규_투약_요소가_빠지면_처방_시각과_메모의_약_이름으로_채우고_모범_글의_키_기호를_뗀다() {
        var s = PC01.answerKey().sbarElements();
        var key = new app.domain.AnswerKey(PC01.answerKey().observationElements(), PC01.answerKey().medicationElements(),
                new app.domain.SbarElements(s.situation(), s.background(), s.assessment(), List.of("HH:mm 정규 투약=없음", "다음 근무 관찰=관찰")));
        var m = PC01.modelAnswer();
        var b = m.sbarReport();
        var rows = List.of(new app.domain.SbarRecommendation("16:00", "불안·초조 다시 오는지 관찰&기록"));
        var m2 = new app.domain.ModelAnswer(m.observation(), m.medication(), null, m.observationRecord(), m.medicationRecord(),
                new app.domain.SbarReport(b.situation(), b.background(), b.assessment(), rows));
        PatientCase broken = withModel(withKey(PC01, key), m2);
        assertTrue(V.check(broken).stream().anyMatch(x -> x.contains("다음 시각 정규 투약")), V.check(broken).toString());
        PatientCase fixed = CaseGenerator.repairSbarKey(broken);
        var rec = fixed.answerKey().sbarElements().recommendation();
        assertTrue(rec.get(0).startsWith("18:30 정규 투약=18:30&"), rec.toString());
        assertEquals(2, rec.size(), rec.toString());
        List<String> p = V.check(fixed);
        assertTrue(p.stream().noneMatch(x -> x.contains("SBAR R") || x.contains("정답 키 기호")), p.toString());
        assertEquals(List.of(), CaseGenerator.modelScoreProblems(fixed));
    }

    @Test
    void 메모에_없는_R_요소는_메모와_모범_R_행에_있는_시각과_낱말로_줄인다() {
        String notes = "01:00라운딩때수면상태살핌", rows = "01:00수면상태관찰";
        assertEquals("01:00 상태 확인=01:00&상태", CaseGenerator.shortenRecommendation("01:00 상태 확인=01:00 상태 확인", notes, rows));
        // 시각이 메모에 없으면 그대로 둔다 (검사기가 거부)
        assertEquals("02:00 상태 확인=02:00 상태 확인", CaseGenerator.shortenRecommendation("02:00 상태 확인=02:00 상태 확인", notes, rows));
    }

    private static List<String> orderProblems(Medication m) {
        return V.check(withOrders(PC01, List.of(m, prn("Lorazepam", "1"))));
    }

    private static List<String> timeProblems(List<String> p) {
        return p.stream().filter(x -> x.contains("허가 용법")).toList();
    }

    // ---- 합성 케이스 도우미 ----

    private static Medication reg(String drug, String dose, String... times) {
        return new Medication("R-" + drug, OrderType.REGULAR, drug, dose, "mg", "PO", "1일 " + times.length + "회", List.of(times), null, null);
    }

    private static Medication prn(String drug, String dose) {
        return new Medication("P-" + drug, OrderType.PRN, drug, dose, "mg", "PO", "필요 시", List.of(), "불안·초조 시", null);
    }

    private static PatientCase withDiagnosis(PatientCase c, String dx) {
        Patient p = c.patient();
        return copy(c, new Patient(p.name(), p.age(), p.sex(), p.patientNo(), p.room(), dx, p.admissionType(), p.admissionDate(), p.hospitalDay()),
                c.orders(), c.answerKey(), c.rawNotes());
    }

    private static PatientCase withAge(PatientCase c, int age) {
        Patient p = c.patient();
        return copy(c, new Patient(p.name(), age, p.sex(), p.patientNo(), p.room(), p.diagnosis(), p.admissionType(), p.admissionDate(), p.hospitalDay()),
                c.orders(), c.answerKey(), c.rawNotes());
    }

    private static PatientCase withOrders(PatientCase c, List<Medication> orders) {
        return copy(c, c.patient(), orders, c.answerKey(), c.rawNotes());
    }

    private static PatientCase withModel(PatientCase c, app.domain.ModelAnswer m) {
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), c.patient(), c.adr(), c.riskTier(),
                c.orders(), c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(), c.briefing(),
                c.sbarReference(), c.answerKey(), m, c.rawNotes(), c.task());
    }

    private static PatientCase withKey(PatientCase c, app.domain.AnswerKey k) {
        return copy(c, c.patient(), c.orders(), k, c.rawNotes());
    }

    private static PatientCase withNotes(PatientCase c, List<RawNote> notes) {
        return copy(c, c.patient(), c.orders(), c.answerKey(), notes);
    }

    private static PatientCase copy(PatientCase c, Patient p, List<Medication> orders, app.domain.AnswerKey k, List<RawNote> notes) {
        return new PatientCase(c.id(), c.title(), c.difficulty(), c.objectives(), c.reviewStatus(), c.source(), p, c.adr(), c.riskTier(),
                orders, c.regimenHistory(), c.lithiumLevel(), c.vitals(), c.observationLog(), c.safetyRounds(), c.briefing(),
                c.sbarReference(), k, c.modelAnswer(), notes, c.task());
    }

    @SuppressWarnings("unused")
    private static String json(PatientCase c) {
        return DomainJson.toJson(c);
    }
}
