package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** 按任务授权后的持久化事实提供有界时间线，所有分页在数据库完成。 */
final class ObservationTimelineRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObservationCursor cursors;

    /** 使用观测专用查询入口现有的JDBC和游标，无独立线程切换。 */
    ObservationTimelineRepository(NamedParameterJdbcTemplate jdbc, ObservationCursor cursors) {
        this.jdbc = jdbc;
        this.cursors = cursors;
    }

    /** 1、校验分页；2、绑定水位；3、只读一页；4、独立定位目标节点；5、返回记录缺口。 */
    Map<String, Object> page(String tenant, String task, Map<String, String> input, String batchSql,
        boolean capturePartial) {
        int size = size(input);
        String focus = input.getOrDefault("focusId", "");
        validateFocus(focus);
        String fingerprint = ObservationCrypto.hash(tenant + "|timeline|" + task + "|" + size + "|" + focus);
        Map<String, Object> parameters = new LinkedHashMap<>(Map.of("tenant", tenant, "task", task, "size", size + 1));
        String snapshot = Instant.now().toString();
        String after = "";
        if (input.containsKey("cursor")) {
            String[] cursor = cursors.decode(input.get("cursor"), fingerprint);
            snapshot = cursor[4];
            parameters.put("lastTime", Timestamp.from(Instant.parse(cursor[2])));
            parameters.put("lastId", new String(Base64.getUrlDecoder().decode(cursor[3]), StandardCharsets.UTF_8));
            after = " AND (q.sortAt>:lastTime OR (q.sortAt=:lastTime AND q.id>:lastId))";
        }
        parameters.put("snapshot", Timestamp.from(Instant.parse(snapshot)));
        String sql = new ObservationTimelineSql(batchSql).query();
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT q.* FROM (" + sql + ") q "
            + "WHERE q.observedAt<=:snapshot" + after + " ORDER BY q.sortAt,q.id LIMIT :size", parameters);
        return response(rows, size, fingerprint, snapshot, focus, sql, parameters, capturePartial);
    }

    /** 游标只来自本页最后一条真实返回行，定位节点不占分页结果或改变排序。 */
    private Map<String, Object> response(List<Map<String, Object>> rows, int size, String fingerprint,
        String snapshot, String focus, String sql, Map<String, Object> parameters, boolean capturePartial) {
        String next = null;
        if (rows.size() > size) {
            rows = rows.subList(0, size);
            Map<String, Object> last = ObservationViews.row(rows.get(rows.size() - 1));
            String id = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(last.get("id").toString().getBytes(StandardCharsets.UTF_8));
            next = cursors.encode(fingerprint, last.get("sortAt").toString(), id, snapshot);
        }
        List<Map<String, Object>> nodes = rows.stream().map(ObservationTimelineView::node).toList();
        Map<String, Object> focused = focus.isEmpty() ? null : focused(focus, sql, parameters);
        boolean partial = capturePartial || nodes.stream().anyMatch(this::missing)
            || (focused != null && missing(focused));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", nodes);
        result.put("nextCursor", next);
        result.put("snapshotAt", snapshot);
        result.put("state", nodes.isEmpty() ? "NO_DATA" : partial ? "PARTIAL" : "OK");
        result.put("sources", ObservationTimelineView.sources(partial, Instant.now().toString()));
        result.put("focusedNode", focused);
        return result;
    }

    /** 查询仍绑定授权任务和原水位，任意其他任务的节点标识无法穿透查询范围。 */
    private Map<String, Object> focused(String focus, String sql, Map<String, Object> parameters) {
        Map<String, Object> selected = new LinkedHashMap<>(parameters);
        selected.put("focus", focus);
        List<Map<String, Object>> nodes = jdbc.queryForList("SELECT q.* FROM (" + sql + ") q "
            + "WHERE q.observedAt<=:snapshot AND q.id=:focus LIMIT 1", selected);
        return nodes.isEmpty() ? null : ObservationTimelineView.node(nodes.get(0));
    }

    /** 空列表不代表数据完备，每个已知缺口都保留在节点中供界面提示。 */
    private boolean missing(Map<String, Object> node) {
        return node.get("missingFields") instanceof List<?> fields && !fields.isEmpty();
    }

    /** 数量由固定边界约束，不允许通过超大页绕过数据库读取预算。 */
    private int size(Map<String, String> input) {
        try {
            int value = Integer.parseInt(input.getOrDefault("size", "50"));
            if (value >= 1 && value <= 100) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // 统一使用安全的参数错误，不向客户端泄漏解析细节。
        }
        throw ObservationException.invalid("时间线每页最多一百项");
    }

    /** 标识仅作为绑定值，长度有界且无控制字符；分页排序标识另作编码避免分隔符歧义。 */
    private void validateFocus(String focus) {
        if (focus.length() > 256 || focus.codePoints().anyMatch(Character::isISOControl)) {
            throw ObservationException.invalid("时间线定位标识不合法");
        }
    }
}
