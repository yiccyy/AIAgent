-- 1、拒绝过期摘要；2、校验更新后的总字节；3、更新摘要但不将失效缓存变为有效。
if redis.call('HGET', KEYS[1], 'cache_layout') ~= '1' then
    redis.call('UNLINK', KEYS[1], KEYS[2])
    return 0
end
local sequence = tonumber(redis.call('HGET', KEYS[1], 'last_summarized_sequence') or '-1')
if sequence > tonumber(ARGV[3]) then return 0 end
if sequence == tonumber(ARGV[3]) and ARGV[2] == '' then return 0 end
local oldSummary = redis.call('HGET', KEYS[1], 'summary') or ''
local oldTool = redis.call('HGET', KEYS[1], 'tool_summary') or ''
local tool = ARGV[2] == '' and oldTool or ARGV[2]
local bytes = tonumber(redis.call('HGET', KEYS[1], 'payload_bytes') or '0')
bytes = bytes - #oldSummary - #oldTool + #ARGV[1] + #tool
if ARGV[7] ~= '1' or bytes > tonumber(ARGV[6]) then
    local last = redis.call('HGET', KEYS[1], 'last_sequence') or '0'
    redis.call('UNLINK', KEYS[1], KEYS[2])
    redis.call('HSET', KEYS[1], 'cache_layout', '1', 'valid', '0', 'last_sequence', last)
else
    redis.call('HSET', KEYS[1], 'summary', ARGV[1], 'tool_summary', tool, 'payload_bytes', bytes)
end
redis.call('HSET', KEYS[1], 'last_summarized_sequence', ARGV[3], 'version', ARGV[3], 'generation', ARGV[5])
redis.call('EXPIRE', KEYS[1], ARGV[4])
redis.call('EXPIRE', KEYS[2], ARGV[4])
return 1
