-- 超限只清理不比当前提交更新的缓存，留下小标记防止旧重建覆盖。
local version = tonumber(redis.call('HGET', KEYS[1], 'version') or '-1')
local last = tonumber(redis.call('HGET', KEYS[1], 'last_sequence') or '0')
if version > tonumber(ARGV[1]) or last > tonumber(ARGV[2]) then return 0 end
redis.call('UNLINK', KEYS[1], KEYS[2])
redis.call('HSET', KEYS[1], 'cache_layout', '1', 'valid', '0',
    'version', ARGV[1], 'last_sequence', ARGV[2], 'generation', ARGV[4])
redis.call('EXPIRE', KEYS[1], ARGV[3])
return 1
