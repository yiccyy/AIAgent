package com.aiagent.agent.observability.management;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 固定首次计费采用的价格，未配置价格也固定为 NO_PRICE，后加价格不悄然重写历史。 */
@Service
@ConditionalOnProperty(name = "app.observability.enabled", havingValue = "true")
public class ObservationPriceService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    /** 装配本组件需要的可信配置与数据访问依赖。 */
    public ObservationPriceService(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        transactions = new TransactionTemplate(manager);
    }

    /** 1、锁住唯一调用；2、检查已有快照；3、读取唯一适用价格；4、永久固定已知或无价格快照。 */
    public void recordPrice(String callId) {
        transactions.executeWithoutResult(status -> {
            List<Map<String, Object>> calls = jdbc.queryForList("SELECT call_id,provider,model,started_at "
                + "FROM model_call_observation WHERE call_id=? FOR UPDATE", callId);
            if (calls.isEmpty() || jdbc.queryForObject("SELECT COUNT(*) FROM model_call_price_snapshot "
                + "WHERE call_id=?", Long.class, callId) != 0) {
                return;
            }
            Map<String, Object> call = calls.get(0);
            List<Map<String, Object>> prices = jdbc.queryForList("SELECT * FROM model_price "
                + "WHERE provider=? AND model=? AND effective_from<=? "
                + "AND (effective_to IS NULL OR effective_to>?) ORDER BY effective_from DESC LIMIT 2",
                call.get("provider"), call.get("model"), call.get("started_at"), call.get("started_at"));
            if (prices.size() > 1) {
                throw new IllegalStateException("同一调用命中重叠价格，拒绝自动选择");
            }
            save(callId, prices.isEmpty() ? null : prices.get(0));
        });
    }

    /** 快照复制价格数值，后续价格表变化不能影响已经产生的计费依据。 */
    private void save(String callId, Map<String, Object> price) {
        jdbc.update("INSERT INTO model_call_price_snapshot(call_id,price_id,currency,input_price,output_price,"
            + "token_unit,price_version,state,recorded_at) VALUES(?,?,?,?,?,?,?,?,?)", callId,
            price == null ? null : price.get("id"), price == null ? null : price.get("currency"),
            price == null ? null : price.get("input_price"), price == null ? null : price.get("output_price"),
            price == null ? null : price.get("token_unit"), price == null ? null : price.get("version"),
            price == null ? "NO_PRICE" : "PRICED", Timestamp.from(Instant.now()));
    }
}
