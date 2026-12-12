package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.example.hospitalagent.client.HospitalApiClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Turns questions into a restricted report query and renders the selected figures from hospital aggregates. */
@Service
public class OperationsWeeklyAgent {
    private static final Logger LOG = LoggerFactory.getLogger(OperationsWeeklyAgent.class);
    private static final String REPORT_PATH = "/api/admin/operations-weekly";
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final Map<String, String> METRICS = Map.of("appointments", "预约记录数",
            "cancellationRate", "取消率", "utilizationRate", "号源利用率");
    private static final List<String> ORDERS = List.of("highest", "lowest", "increase", "decrease");
    private final HospitalApiClient hospital;
    private final DeepSeekClient model;
    private final ObjectMapper json;

    public OperationsWeeklyAgent(HospitalApiClient hospital, DeepSeekClient model, ObjectMapper json) {
        this.hospital = hospital;
        this.model = model;
        this.json = json;
    }

    /** The hospital checks the admin role before any request reaches the model. */
    public Brief ask(String question, LocalDate selectedWeek, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请以管理员身份登录");
        }
        JsonNode report = getReport(selectedWeek, authorization);
        LocalDate selected = LocalDate.parse(report.path("weekStart").asText());
        JsonNode plan = model.structuredAnswer("""
                你负责医院运营周报的查询规划。今天是 %s（上海）。页面选定的周一是 %s。
                周报比较一个完整自然周和它的前一周。用户明确说“上周”时用当前日期推算上个自然周。
                没有明确指定周次时使用页面所选周。两个周次的比较以较晚那周的周一为 weekStart。
                只支持预约记录数 appointments、取消率 cancellationRate 或号源利用率 utilizationRate。
                选最相关的一项作为 metric，默认 utilizationRate。
                order 填 highest、lowest、increase、decrease，默认 highest。“增幅最大”“降幅最大”选择变化排序。
                limit 按明确要求填 1 到 20 的整数，默认 5。department 只填用户明确提到的单个科室名，否则填空字符串。
                用户要查其他业务、其他指标或非相邻整周的区间时填 {"supported":false}。
                只输出 JSON，例如 {"supported":true,"weekStart":"%s","metric":"utilizationRate","order":"highest","limit":5,"department":""}。
                """.formatted(LocalDate.now(SHANGHAI), selected, selected), question);
        if (!plan.path("supported").asBoolean()) {
            return new Brief("请询问相邻两个完整自然周的预约记录数、取消率或号源利用率。", report, List.of());
        }
        String metric = plan.path("metric").asText();
        String order = plan.path("order").asText();
        if (!METRICS.containsKey(metric) || !ORDERS.contains(order)
                || !plan.path("limit").isIntegralNumber() || !plan.path("limit").canConvertToInt()) throw invalidPlan();
        LocalDate week = parseWeek(plan.path("weekStart").asText());
        if (!week.equals(selected)) report = getReport(week, authorization);
        if (!report.path("missingDays").isEmpty()) {
            return new Brief("所选两周还有日期待汇总。回补后即可查询周报。", report, List.of());
        }
        String department = plan.path("department").asText().strip();
        int limit = Math.max(1, Math.min(20, plan.path("limit").intValue()));
        List<Finding> findings = rank(report, metric, order, department, limit);
        String reply = findings.isEmpty() ? "所选周期内没有符合条件的" + METRICS.get(metric) + "数据。"
                : summarize(findings, METRICS.get(metric), order, !metric.equals("appointments"));
        if (findings.size() > 1) {
            String highlights = highlights(question, metric, findings);
            if (!highlights.isBlank()) reply += "\n\n" + highlights;
        }
        return new Brief(reply, report, findings);
    }

    private LocalDate parseWeek(String value) {
        try {
            LocalDate week = LocalDate.parse(value);
            LocalDate today = LocalDate.now(SHANGHAI);
            if (week.getDayOfWeek() == DayOfWeek.MONDAY && week.plusDays(6).isBefore(today)) return week;
        } catch (DateTimeParseException ignored) {
            // Only complete calendar weeks are comparable.
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请查询已结束的完整自然周");
    }

    private JsonNode getReport(LocalDate week, String authorization) {
        JsonNode report = hospital.get(REPORT_PATH, week == null ? Map.of() : Map.of("weekStart", week), authorization);
        if (report == null || !report.path("departments").isArray() || !report.path("missingDays").isArray()
                || !report.path("weekStart").isTextual()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院周报响应异常");
        }
        return report;
    }

    /** Rank using original decimal values, including null handling and a stable department ID tiebreaker. */
    private List<Finding> rank(JsonNode report, String metric, String order, String department, int limit) {
        List<Finding> findings = new ArrayList<>();
        boolean byChange = order.equals("increase") || order.equals("decrease");
        for (JsonNode row : report.path("departments")) {
            String name = row.path("deptName").asText();
            JsonNode current = row.path("current").path(metric);
            JsonNode previous = row.path("previous").path(metric);
            if (!name.contains(department) || !current.isNumber()) continue;
            BigDecimal previousValue = previous.isNumber() ? previous.decimalValue() : null;
            BigDecimal change = previousValue == null ? null : current.decimalValue().subtract(previousValue);
            if (byChange && (change == null || (order.equals("increase") ? change.signum() <= 0 : change.signum() >= 0))) continue;
            findings.add(new Finding(row.path("deptId").asInt(), name, current.decimalValue(), previousValue, change));
        }
        Comparator<Finding> ordering = Comparator.comparing(byChange ? Finding::change : Finding::current);
        if (order.equals("highest") || order.equals("increase")) ordering = ordering.reversed();
        return findings.stream().sorted(ordering.thenComparingInt(Finding::deptId)).limit(limit).toList();
    }

    private String summarize(List<Finding> findings, String metric, String order, boolean percent) {
        String heading = switch (order) {
            case "lowest" -> "按" + metric + "从低到高";
            case "increase" -> "按" + metric + "环比增量从高到低";
            case "decrease" -> "按" + metric + "环比降幅从大到小";
            default -> "按" + metric + "从高到低";
        };
        String unit = percent ? "%" : " 条";
        String lines = String.join("\n", findings.stream().map(row -> row.deptName() + "为 " + row.current().toPlainString()
                + unit + (row.previous() == null ? "，前一周无可比数据。" : "，前一周为 "
                + row.previous().toPlainString() + unit + "，" + changeText(row.change(), percent))).toList());
        return heading + "列出 " + findings.size() + " 个科室。\n" + lines;
    }

    private String changeText(BigDecimal change, boolean percent) {
        if (change.signum() == 0) return "与前一周持平。";
        return (change.signum() > 0 ? "上升 " : "下降 ") + change.abs().toPlainString()
                + (percent ? " 个百分点。" : " 条。");
    }

    /** DeepSeek selects relevant comparisons from the grounded result. The server renders their numeric values. */
    private String highlights(String question, String metric, List<Finding> findings) {
        JsonNode selected;
        try {
            selected = model.structuredAnswer("""
                    根据 question 从 findings 选出最多两个最值得管理员关注的环比变化。
                    change 为两周差值，只有非零且可比较的行可选。保持与问题相关，优先关注差值明显的科室。
                    只输出 JSON {"departmentIds":[实际选中的科室ID]}。没有合适数据返回空数组。
                    """, json.valueToTree(Map.of("question", question, "metric", METRICS.get(metric), "findings", findings)).toString());
        } catch (RestClientException e) {
            LOG.warn("周报重点摘要生成失败，异常类型 {}", e.getClass().getSimpleName());
            return "";
        }
        if (!selected.path("departmentIds").isArray()) return "";
        var ids = new LinkedHashSet<Integer>();
        for (JsonNode id : selected.path("departmentIds")) {
            if (id.isIntegralNumber() && id.canConvertToInt()) ids.add(id.intValue());
        }
        var comparisons = new ArrayList<String>();
        for (int id : ids) {
            for (Finding row : findings) {
                if (row.deptId() == id && row.change() != null && row.change().signum() != 0) {
                    comparisons.add(row.deptName() + "的" + METRICS.get(metric) + changeText(row.change(), !metric.equals("appointments")));
                }
            }
            if (comparisons.size() == 2) break;
        }
        return comparisons.isEmpty() ? "" : "值得关注的环比变化\n" + String.join("\n", comparisons);
    }

    private ResponseStatusException invalidPlan() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "模型返回的周报查询条件无效");
    }

    public record Brief(String reply, JsonNode report, List<Finding> findings) {}
    public record Finding(int deptId, String deptName, BigDecimal current, BigDecimal previous, BigDecimal change) {}
}
