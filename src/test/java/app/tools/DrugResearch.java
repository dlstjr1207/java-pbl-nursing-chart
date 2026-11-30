package app.tools;

import app.drugs.*;
import com.google.gson.*;
import java.io.Reader;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/**
 * 진단 확장 조사 (D42, 개발용). 성분마다 식약처 허가정보에서 대표 제품 1개(정상·단일 성분·경구, 가장 먼저 허가된 것)를 고르고
 * 상세(효능효과·용법용량)와 DUR(노인주의·특정연령대금기·용량주의)을 받는다. 키·주소는 출력하지 않는다.
 * 실행(키는 config/ai.properties의 drug.apiKey): java -cp target/classes:target/test-classes:<의존성> app.tools.DrugResearch <결과 JSON>
 * 결과는 docs/검증/진단확장-조사.md와 drug-info.json(새 약)·진단확장-DUR원문.json에 옮겼다.
 */
public class DrugResearch {
  static final String BASE = "https://apis.data.go.kr/1471000/";
  static String key;
  static final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  // 성분(검색어) 목록: 영문명, 검색어
  // 영문명, 검색어, 대표 제품을 고를 때 효능효과에 있어야 하는 글(정규식, 조사 대상 질환)
  static final String[][] INGR = {
    {"Risperidone","리스페리돈","조현병|정신분열"},{"Quetiapine","쿠에티아핀","조현병|정신분열"},{"Divalproex","디발프로엑스","조증|양극성"},
    {"Escitalopram","에스시탈로프람","우울"},{"Sertraline","설트랄린","우울"},{"Mirtazapine","미르타자핀","우울"},{"Paroxetine","파록세틴","우울"},
    {"Alprazolam","알프라졸람","불안"},{"Fluoxetine","플루옥세틴","우울"},{"Fluvoxamine","플루복사민","강박"},
    {"Methylphenidate","메틸페니데이트","성인"},{"Atomoxetine","아토목세틴","성인"},
    {"Naltrexone","날트렉손","알코올"},{"Acamprosate","아캄프로세이트","알코올"},
    {"Diazepam","디아제팜","알코올"},{"Chlordiazepoxide","클로르디아제폭시드","알코올"},{"Lorazepam","로라제팜","알코올"},
    {"Donepezil","도네페질","치매|알츠하이머"},{"Rivastigmine","리바스티그민","치매|알츠하이머"},{"Memantine","메만틴","치매|알츠하이머"}};

  static String get(String path, String params) throws Exception {
    String url = BASE + path + "?serviceKey=" + URLEncoder.encode(key, StandardCharsets.UTF_8) + "&type=json&" + params;
    for (int t = 0; t < 3; t++) {
      try {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(40)).GET().build(),
            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String b = r.body() == null ? "" : r.body().replace(key, "****");
        if (r.statusCode() == 200 && b.trim().startsWith("{")) return b;
        System.out.println("  HTTP " + r.statusCode() + " 재시도: " + b.substring(0, Math.min(150, b.length())).replaceAll("\\s+"," "));
      } catch (Exception e) { System.out.println("  오류 " + e.getClass().getSimpleName() + " 재시도"); }
      Thread.sleep(1500);
    }
    throw new RuntimeException("API 실패: " + path);
  }
  static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }
  static JsonArray items(String body) {
    JsonObject root = JsonParser.parseString(body).getAsJsonObject();
    JsonObject h = root.getAsJsonObject("header");
    if (h != null && !"00".equals(h.get("resultCode").getAsString())) throw new RuntimeException("resultCode " + h);
    JsonObject b = root.getAsJsonObject("body");
    JsonElement it = b == null ? null : b.get("items");
    if (it == null || it.isJsonNull()) return new JsonArray();
    if (it.isJsonArray()) return it.getAsJsonArray();
    JsonArray a = new JsonArray(); a.add(it); return a;
  }
  static int total(String body) {
    JsonObject b = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("body");
    return b == null || !b.has("totalCount") ? 0 : b.get("totalCount").getAsInt();
  }
  static String s(JsonObject o, String k) { JsonElement e = o.get(k); return e == null || e.isJsonNull() ? "" : e.getAsString(); }

  static boolean oral(String name) {
    if (name.matches(".*(주사|패취|패치|첩부|좌제|외용|점안|흡입|시럽|액|산\\(|과립|현탁).*")) return false;
    return name.matches(".*(정|캡슐|서방).*");
  }

  public static void main(String[] a) throws Exception {
    Properties p = new Properties();
    try (Reader r = Files.newBufferedReader(Path.of("config","ai.properties"), StandardCharsets.UTF_8)) { p.load(r); }
    key = p.getProperty("drug.apiKey","").trim();
    if (key.isEmpty()) { System.out.println("drug.apiKey 없음"); return; }
    JsonArray out = new JsonArray();
    for (String[] g : INGR) {
      System.out.println("== " + g[0] + " (" + g[1] + ")");
      List<JsonObject> all = new ArrayList<>();
      int page = 1, tot;
      do {
        String body = get("DrugPrdtPrmsnInfoService08/getDrugPrdtPrmsnInq08", "pageNo=" + page + "&numOfRows=100&item_name=" + enc(g[1]));
        tot = total(body);
        for (JsonElement e : items(body)) all.add(e.getAsJsonObject());
        page++;
      } while ((page - 1) * 100 < tot && page <= 6);
      List<JsonObject> ok = new ArrayList<>();
      for (JsonObject o : all) {
        if (!"정상".equals(s(o,"CANCEL_NAME"))) continue;
        // 단일 성분: 성분 이름(영문)이 모두 같은 것 (서방정은 같은 성분이 여러 줄로 적힌다)
        String[] ing = s(o,"ITEM_INGR_NAME").split("/");
        if (Arrays.stream(ing).map(String::trim).distinct().count() != 1) continue;
        if (!oral(s(o,"ITEM_NAME"))) continue;
        ok.add(o);
      }
      ok.sort(Comparator.comparing((JsonObject o) -> s(o,"ITEM_PERMIT_DATE")).thenComparing(o -> s(o,"ITEM_SEQ")));
      System.out.println("  전체 " + tot + "개, 정상·단일·경구 " + ok.size() + "개");
      JsonObject rec = new JsonObject();
      rec.addProperty("ingredient", g[0]); rec.addProperty("searchWord", g[1]);
      rec.addProperty("listTotal", tot); rec.addProperty("oralCandidates", ok.size());
      if (ok.isEmpty()) { out.add(rec); continue; }
      // 가장 먼저 허가된 것부터 상세를 받아, 효능효과에 조사 대상 질환 글이 있는 첫 제품을 대표로 (최대 15개 확인)
      JsonObject pick = null; DrugInfo info = null; boolean matched = false;
      for (int k = 0; k < Math.min(15, ok.size()); k++) {
        JsonObject o = ok.get(k);
        String d = get("DrugPrdtPrmsnInfoService08/getDrugPrdtPrmsnDtlInq08", "pageNo=1&numOfRows=100&item_name=" + enc(s(o,"ITEM_NAME")));
        DrugInfo x;
        try { x = DrugInfoParser.parse(d, g[0], s(o,"ITEM_SEQ")); } catch (RuntimeException e) { continue; }
        if (pick == null) { pick = o; info = x; }
        if (java.util.regex.Pattern.compile(g[2]).matcher(x.efficacy()).find()) { pick = o; info = x; matched = true; break; }
      }
      if (pick == null) { out.add(rec); continue; }
      String seq = s(pick,"ITEM_SEQ"), name = s(pick,"ITEM_NAME");
      rec.addProperty("targetPattern", g[2]); rec.addProperty("efficacyMatched", matched);
      System.out.println("  대표: " + name + " / " + s(pick,"ENTP_NAME") + " / 허가 " + s(pick,"ITEM_PERMIT_DATE") + " / " + seq + " / 효능 일치 " + matched);
      rec.add("drugInfo", new Gson().toJsonTree(info));
      JsonObject dur = new JsonObject();
      for (String[] d : new String[][]{{"노인주의","getOdsnAtentInfoList03"},{"특정연령대금기","getSpcifyAgrdeTabooInfoList03"},{"용량주의","getCpctyAtentInfoList03"}}) {
        String b = get("DURPrdlstInfoService03/" + d[1], "pageNo=1&numOfRows=20&itemSeq=" + seq);
        dur.add(d[0], items(b));
        System.out.println("  DUR " + d[0] + ": " + items(b).size() + "건");
      }
      rec.add("dur", dur);
      out.add(rec);
      Thread.sleep(300);
    }
    Files.writeString(Path.of(a[0]), new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(out));
    System.out.println("저장: " + a[0]);
  }
}
