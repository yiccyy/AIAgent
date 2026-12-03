-- 读取结束只校验更新标识和条数，不重复传输整份摘要。
if redis.call('HGET', KEYS[1], 'valid') ~= '1' then return 0 end
if redis.call('HGET', KEYS[1], 'generation') ~= ARGV[1] then return 0 end
if redis.call('HGET', KEYS[1], 'item_count') ~= ARGV[2] then return 0 end
if redis.call('LLEN', KEYS[2]) ~= tonumber(ARGV[2]) then return 0 end
return 1
