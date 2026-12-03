-- 1、拒绝旧结构和超限缓存；2、验证完整性；3、返回有界的元数据。
if redis.call('HGET', KEYS[1], 'cache_layout') ~= '1' then
    redis.call('UNLINK', KEYS[1], KEYS[2])
    return {}
end
if redis.call('HGET', KEYS[1], 'valid') ~= '1' then return {} end
local count = tonumber(redis.call('HGET', KEYS[1], 'item_count') or '-1')
local bytes = tonumber(redis.call('HGET', KEYS[1], 'payload_bytes') or '-1')
local entry = tonumber(redis.call('HGET', KEYS[1], 'max_entry_bytes') or '-1')
if count < 0 or count > tonumber(ARGV[1]) or bytes < 0 or bytes > tonumber(ARGV[2])
    or entry < 0 or entry > tonumber(ARGV[3]) then
    redis.call('UNLINK', KEYS[1], KEYS[2])
    return {}
end
-- 实际摘要长度也核对一次，避免布局升级或异常写入留下过大的正文。
local headerBytes = redis.call('HSTRLEN', KEYS[1], 'context')
    + redis.call('HSTRLEN', KEYS[1], 'summary') + redis.call('HSTRLEN', KEYS[1], 'tool_summary')
if headerBytes > tonumber(ARGV[2]) or redis.call('HLEN', KEYS[1]) > 24 then
    redis.call('UNLINK', KEYS[1], KEYS[2])
    return {}
end
if count ~= redis.call('LLEN', KEYS[2]) then return {} end
return redis.call('HGETALL', KEYS[1])
