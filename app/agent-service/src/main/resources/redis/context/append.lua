-- 1、检查位置和列表完整性；2、按真实字节数限额；3、追加并刷新读取版本。
if redis.call('HGET', KEYS[1], 'cache_layout') ~= '1' then
    redis.call('UNLINK', KEYS[1], KEYS[2])
    return 0
end
if redis.call('HGET', KEYS[1], 'valid') ~= '1' then return 0 end
local last = tonumber(redis.call('HGET', KEYS[1], 'last_sequence') or '0')
if tonumber(ARGV[1]) <= last then return 1 end
local count = tonumber(redis.call('HGET', KEYS[1], 'item_count') or '-1')
local bytes = tonumber(redis.call('HGET', KEYS[1], 'payload_bytes') or '-1')
if ARGV[8] ~= '1' or tonumber(ARGV[1]) ~= last + 1 or count ~= redis.call('LLEN', KEYS[2])
    or count + 1 > tonumber(ARGV[4]) or bytes < 0 or bytes + #ARGV[2] > tonumber(ARGV[5]) then
    local version = redis.call('HGET', KEYS[1], 'version') or '0'
    redis.call('UNLINK', KEYS[1], KEYS[2])
    redis.call('HSET', KEYS[1], 'cache_layout', '1', 'valid', '0', 'version', version,
        'last_sequence', ARGV[1], 'generation', ARGV[6])
    redis.call('EXPIRE', KEYS[1], ARGV[3])
    return -1
end
redis.call('RPUSH', KEYS[2], ARGV[2])
redis.call('HSET', KEYS[1], 'last_sequence', ARGV[1], 'item_count', count + 1,
    'payload_bytes', bytes + #ARGV[2], 'generation', ARGV[6])
local entry = tonumber(redis.call('HGET', KEYS[1], 'max_entry_bytes') or '0')
if #ARGV[2] > entry then redis.call('HSET', KEYS[1], 'max_entry_bytes', #ARGV[2]) end
redis.call('HINCRBY', KEYS[1], 'user_message_count', ARGV[7])
redis.call('EXPIRE', KEYS[1], ARGV[3])
redis.call('EXPIRE', KEYS[2], ARGV[3])
return 1
