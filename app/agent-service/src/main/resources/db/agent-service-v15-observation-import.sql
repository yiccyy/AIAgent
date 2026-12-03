-- 受控导入与首次价格快照，显式迁移；已计费调用的无价格状态也不能被后来价格覆盖。
CREATE TABLE observation_import (
    id BIGINT NOT NULL AUTO_INCREMENT COMMENT '导入标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '明确授权租户',
    import_type VARCHAR(20) NOT NULL COMMENT '评测或价格',
    source_hash CHAR(64) NOT NULL COMMENT '核验的原始文件摘要',
    target_id VARCHAR(64) NOT NULL COMMENT '导入运行或价格标识',
    created_at DATETIME(6) NOT NULL COMMENT '导入绝对时间',
    PRIMARY KEY(id), UNIQUE KEY uk_import_source(tenant_id,import_type,source_hash)
) COMMENT='幂等离线导入记录';
CREATE TABLE evaluation_sample (
    run_id CHAR(36) NOT NULL COMMENT '评测运行标识',
    tenant_id VARCHAR(64) NOT NULL COMMENT '已核验租户',
    sample_id VARCHAR(128) NOT NULL COMMENT '去重样本标识',
    task_id CHAR(36) NULL COMMENT '已核验归属的可选任务',
    passed BOOLEAN NOT NULL COMMENT '样本是否通过',
    method VARCHAR(32) NOT NULL COMMENT '规则人工或模型评测',
    created_at DATETIME(6) NOT NULL COMMENT '导入绝对时间',
    PRIMARY KEY(run_id,sample_id), KEY idx_sample_tenant(tenant_id,run_id,sample_id)
) COMMENT='脱敏评测样本事实';
CREATE TABLE model_price_lock (
    provider VARCHAR(128) NOT NULL COMMENT '提供方',
    model VARCHAR(128) NOT NULL COMMENT '模型',
    PRIMARY KEY(provider,model)
) COMMENT='价格导入区间校验串行锁';
CREATE TABLE model_call_price_snapshot (
    call_id CHAR(36) NOT NULL COMMENT '唯一模型调用',
    price_id BIGINT NULL COMMENT '首次采用价格或空',
    currency VARCHAR(8) NULL COMMENT '冻结币种',
    input_price DECIMAL(20,10) NULL COMMENT '冻结输入价格',
    output_price DECIMAL(20,10) NULL COMMENT '冻结输出价格',
    token_unit BIGINT NULL COMMENT '冻结价格单位',
    price_version VARCHAR(64) NULL COMMENT '冻结价格版本',
    state VARCHAR(20) NOT NULL COMMENT 'PRICED 或 NO_PRICE',
    recorded_at DATETIME(6) NOT NULL COMMENT '首次计费依据固定时间',
    PRIMARY KEY(call_id), KEY idx_snapshot_price(price_id)
) COMMENT='不可覆盖的首次价格快照';
ALTER TABLE model_price ADD CONSTRAINT uk_price_version UNIQUE(provider,model,version);
ALTER TABLE model_price ADD CONSTRAINT ck_price_value CHECK(input_price>=0 AND output_price>=0 AND token_unit>0);
ALTER TABLE model_price ADD CONSTRAINT ck_price_interval CHECK(effective_to IS NULL OR effective_to>effective_from);
