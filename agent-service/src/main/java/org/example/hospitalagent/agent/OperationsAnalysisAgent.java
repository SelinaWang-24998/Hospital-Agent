package org.example.hospitalagent.agent;

import com.fasterxml.jackson.databind.JsonNode;
import org.example.hospitalagent.client.HospitalApiClient;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Chooses a predefined analysis, computes its values and assembles the report and chart dataset. */
@Service
public class OperationsAnalysisAgent {
    private static final String DATASET_PATH = "/api/admin/operations-analysis";
    private final HospitalApiClient hospital;
    private final DeepSeekClient model;

    public OperationsAnalysisAgent(HospitalApiClient hospital, DeepSeekClient model) {
        this.hospital = hospital;
        this.model = model;
    }

    /** Hospital authorization and data checks happen before any model call. */
    public Report analyze(String question, LocalDate from, LocalDate to, String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ") || authorization.substring(7).isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请以管理员身份登录");
        }
        Map<String, LocalDate> query = new LinkedHashMap<>();
        if (from != null) query.put("from", from);
        if (to != null) query.put("to", to);
        JsonNode data = hospital.get(DATASET_PATH, query, authorization);
        if (data == null || !data.path("daily").isArray() || !data.path("quality").isArray()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "医院分析数据格式异常");
        }
        LocalDate start = LocalDate.parse(data.path("from").asText());
        LocalDate end = LocalDate.parse(data.path("to").asText());
        LocalDate previousStart = LocalDate.parse(data.path("previousFrom").asText());
        LocalDate previousEnd = LocalDate.parse(data.path("previousTo").asText());
        var departments = new LinkedHashMap<Integer, String>();
        for (JsonNode daily : data.path("daily")) {
            departments.put(daily.path("departmentId").intValue(), daily.path("department").asText());
        }
        Plan plan = choose(question.strip(), departments);
        List<JsonNode> selected = new ArrayList<>();
        for (JsonNode daily : data.path("daily")) {
            if (plan.departmentId() == 0 || plan.departmentId() == daily.path("departmentId").intValue()) selected.add(daily);
        }
        var current = selected.stream().filter(row -> !LocalDate.parse(row.path("day").asText()).isBefore(start)).toList();
        var previous = selected.stream().filter(row -> LocalDate.parse(row.path("day").asText()).isBefore(start)).toList();
        List<Row> rows = switch (plan.tool()) {
            case OVERVIEW -> overview(current);
            case RANKING -> ranking(current, plan);
            case TREND -> trend(current, start, end, plan.metric());
            case COMPARISON -> List.of(
                    new Row(previousStart + " 至 " + previousEnd, Counts.of(previous).value(plan.metric(), !previous.isEmpty()), plan.metric().unit),
                    new Row(start + " 至 " + end, Counts.of(current).value(plan.metric(), !current.isEmpty()), plan.metric().unit));
        };
        Chart chart = chart(plan, rows);
        String scope = plan.departmentId() == 0 ? "全部科室" : departments.get(plan.departmentId());
        return new Report(start, end, previousStart, previousEnd, question, scope, plan.tool().label, plan.source(), data.path("quality"),
                rows, chart, conclude(plan, rows, current.isEmpty(), previous.isEmpty()));
    }

    private Plan choose(String question, Map<Integer, String> departments) {
        if (question.isBlank()) return new Plan(Analysis.OVERVIEW, Metric.APPOINTMENTS, 0, 5, false, "系统概览");
        try {
            JsonNode output = model.structuredAnswer("""
                    选择一个医院挂号运营分析工具。页面已指定日期范围，比较工具使用相同长度的紧邻前期。
                    tool 可选 OVERVIEW（指标概览）、TREND（按天趋势）、RANKING（科室排名）、COMPARISON（前后期比较）。
                    明确问最高、最低、前几名时使用 RANKING，问逐日变化使用 TREND，问相比前期使用 COMPARISON。
                    metric 可选 APPOINTMENTS、CANCELLATION_RATE、UTILIZATION。limit 是 1 至 20 的排名条数。
                    departmentId 是清单中的科室 ID，只在问题明确指出一个科室时填写，否则填 0。
                    仅输出 JSON {"tool":"OVERVIEW","metric":"APPOINTMENTS","departmentId":0,"limit":5,"ascending":false}。
                    若请求的业务、指标或计算方式不支持，输出 {"supported":false}。
                    科室清单如下。%s
                    """.formatted(departments), question);
            if (output.path("supported").isBoolean() && !output.path("supported").asBoolean()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择预约记录数、取消率或号源利用率的概览、趋势、排名或前后期对比");
            }
            int department = output.path("departmentId").asInt(0);
            if (department != 0 && (!departments.containsKey(department) || !question.contains(departments.get(department)))) {
                department = 0;
            }
            return new Plan(Analysis.valueOf(output.path("tool").asText()), Metric.valueOf(output.path("metric").asText()),
                    department, Math.max(1, Math.min(20, output.path("limit").asInt(5))),
                    output.path("ascending").asBoolean(), "DeepSeek");
        } catch (RestClientException | IllegalArgumentException failure) {
            // Recognize the documented tasks with local rules when model planning is unavailable.
            Metric metric = question.contains("利用率") ? Metric.UTILIZATION
                    : question.contains("取消率") || question.contains("退号率") ? Metric.CANCELLATION_RATE : Metric.APPOINTMENTS;
            boolean lowest = question.contains("最低") || question.contains("最少");
            Analysis tool = lowest || question.matches(".*(排名|最高|最多|前几|前[一二三四五六七八九十0-9]).*") ? Analysis.RANKING
                    : question.matches(".*(趋势|逐日|每天|按日).*") ? Analysis.TREND
                    : question.matches(".*(对比|相比|比较|环比|前一期|前一周).*") ? Analysis.COMPARISON : Analysis.OVERVIEW;
            int department = departments.entrySet().stream().filter(entry -> question.contains(entry.getValue()))
                    .max(Comparator.comparingInt(entry -> entry.getValue().length())).map(Map.Entry::getKey).orElse(0);
            var limit = java.util.regex.Pattern.compile("前\\s*(\\d{1,2}|[一二三四五六七八九十])").matcher(question);
            int size = 5;
            if (limit.find()) {
                String value = limit.group(1);
                size = Character.isDigit(value.charAt(0)) ? Integer.parseInt(value) : "一二三四五六七八九十".indexOf(value) + 1;
            }
            return new Plan(tool, metric, department, Math.max(1, Math.min(20, size)), lowest, "本地规则");
        }
    }

    private List<Row> overview(List<JsonNode> current) {
        Counts total = Counts.of(current);
        return List.of(new Row("预约记录数", total.value(Metric.APPOINTMENTS, !current.isEmpty()), "条"),
                new Row("取消记录数", current.isEmpty() ? null : BigDecimal.valueOf(total.cancellations), "条"),
                new Row("取消率", total.value(Metric.CANCELLATION_RATE, !current.isEmpty()), "%"),
                new Row("号源总容量", current.isEmpty() ? null : BigDecimal.valueOf(total.capacity), "个"),
                new Row("占用号源", current.isEmpty() ? null : BigDecimal.valueOf(total.occupied), "个"),
                new Row("号源利用率", total.value(Metric.UTILIZATION, !current.isEmpty()), "%"));
    }

    private List<Row> ranking(List<JsonNode> current, Plan plan) {
        Map<String, Counts> groups = new LinkedHashMap<>();
        for (JsonNode row : current) groups.computeIfAbsent(row.path("department").asText(), ignored -> new Counts()).add(row);
        Comparator<Row> byValue = Comparator.comparing(Row::value);
        if (!plan.ascending()) byValue = byValue.reversed();
        return groups.entrySet().stream().map(entry -> new Row(entry.getKey(),
                        entry.getValue().value(plan.metric(), true), plan.metric().unit))
                .filter(row -> row.value() != null).sorted(byValue.thenComparing(Row::label)).limit(plan.limit()).toList();
    }

    private List<Row> trend(List<JsonNode> current, LocalDate start, LocalDate end, Metric metric) {
        Map<String, Counts> days = new LinkedHashMap<>();
        for (JsonNode row : current) days.computeIfAbsent(row.path("day").asText(), ignored -> new Counts()).add(row);
        return start.datesUntil(end.plusDays(1)).map(day -> {
            Counts counts = days.get(day.toString());
            return new Row(day.toString(), counts == null ? null : counts.value(metric, true), metric.unit);
        }).toList();
    }

    /** Chart and report descriptions both derive from the same result rows. */
    private Chart chart(Plan plan, List<Row> rows) {
        if (plan.tool() == Analysis.OVERVIEW) {
            return new Chart("bar", "号源与预约数量", "个 / 条", rows.stream().filter(row -> !row.unit().equals("%")).toList());
        }
        return new Chart(plan.tool() == Analysis.TREND ? "line" : "bar", plan.metric().label, plan.metric().unit, rows);
    }

    private String conclude(Plan plan, List<Row> rows, boolean currentEmpty, boolean previousEmpty) {
        if (currentEmpty) return "所选时间和科室没有可纳入统计的记录。请查看数据质量检查结果。";
        List<Row> valid = rows.stream().filter(row -> row.value() != null).toList();
        if (valid.isEmpty()) return "所选指标缺少有效分母或可比较数据。";
        return switch (plan.tool()) {
            case OVERVIEW -> String.join("，", valid.stream().map(row -> row.label() + "为 " + display(row)).toList()) + "。";
            case RANKING -> "按" + plan.metric().label + (plan.ascending() ? "从低到高" : "从高到低") + "展示 "
                    + valid.size() + " 个科室，首位是 " + valid.get(0).label() + "（" + display(valid.get(0)) + "）。";
            case TREND -> {
                Row peak = valid.stream().max(Comparator.comparing(Row::value)).orElseThrow();
                yield "共有 " + valid.size() + " 天可计算" + plan.metric().label + "，最高值出现在 " + peak.label()
                        + "（" + display(peak) + "）。";
            }
            case COMPARISON -> {
                Row prior = rows.get(0);
                Row now = rows.get(1);
                if (now.value() == null) yield "所选期间的" + plan.metric().label + "缺少有效分母。";
                if (previousEmpty || prior.value() == null) yield "所选期间为 " + display(now) + "，前期无可比数据。";
                BigDecimal delta = now.value().subtract(prior.value());
                String change = delta.signum() == 0 ? "前后期持平" : (delta.signum() > 0 ? "增加 " : "减少 ")
                        + delta.abs().toPlainString() + (plan.metric() == Metric.APPOINTMENTS ? " 条" : " 个百分点");
                yield "所选期间为 " + display(now) + "，前期为 " + display(prior) + "，" + change + "。";
            }
        };
    }

    private String display(Row row) {
        return row.value().toPlainString() + row.unit();
    }

    private enum Analysis {
        OVERVIEW("指标概览"), TREND("逐日趋势"), RANKING("科室排名"), COMPARISON("前后期比较");
        final String label;
        Analysis(String label) { this.label = label; }
    }

    private enum Metric {
        APPOINTMENTS("预约记录数", "条"), CANCELLATION_RATE("取消率", "%"), UTILIZATION("号源利用率", "%");
        final String label;
        final String unit;
        Metric(String label, String unit) {
            this.label = label;
            this.unit = unit;
        }
    }

    private static final class Counts {
        long appointments;
        long cancellations;
        long capacity;
        long occupied;

        static Counts of(List<JsonNode> rows) {
            Counts result = new Counts();
            rows.forEach(result::add);
            return result;
        }

        void add(JsonNode row) {
            appointments += row.path("appointments").asLong();
            cancellations += row.path("cancellations").asLong();
            capacity += row.path("capacity").asLong();
            occupied += row.path("occupied").asLong();
        }

        BigDecimal value(Metric metric, boolean hasRows) {
            if (!hasRows) return null;
            return switch (metric) {
                case APPOINTMENTS -> BigDecimal.valueOf(appointments);
                case CANCELLATION_RATE -> percent(cancellations, appointments);
                case UTILIZATION -> percent(occupied, capacity);
            };
        }

        private BigDecimal percent(long numerator, long denominator) {
            return denominator == 0 ? null : BigDecimal.valueOf(numerator).movePointRight(2)
                    .divide(BigDecimal.valueOf(denominator), 2, RoundingMode.HALF_UP);
        }
    }

    private record Plan(Analysis tool, Metric metric, int departmentId, int limit, boolean ascending, String source) {}
    public record Row(String label, BigDecimal value, String unit) {}
    public record Chart(String kind, String title, String unit, List<Row> points) {}
    public record Report(LocalDate from, LocalDate to, LocalDate previousFrom, LocalDate previousTo,
                         String question, String scope, String method, String selection, JsonNode quality,
                         List<Row> rows, Chart chart, String conclusion) {}
}
