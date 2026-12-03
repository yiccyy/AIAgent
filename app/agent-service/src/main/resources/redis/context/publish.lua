-- 1、拒绝迟到写入；2、校验暂存完整性；3、原子发布两个正式键。
local version = tonumber(redis.call('HGET', KEYS[1], 'version') or '-1')
local last = tonumber(redis.call('HGET', KEYS[1], 'last_sequence') or '0')
if version > tonumber(ARGV[1]) or last > tonumber(ARGV[2]) then return 0 end
local generation = redis.call('HGET', KEYS[1], 'generation') or ''
if generation ~= ARGV[3] then return 0 end
if redis.call('LLEN', KEYS[3]) ~= tonumber(ARGV[4]) then return 0 end
redis.call('UNLINK', KEYS[1], KEYS[2])
if tonumber(ARGV[4]) > 0 then redis.call('RENAME', KEYS[3], KEYS[2]) end
for i = 6, #ARGV, 2 do redis.call('HSET', KEYS[1], ARGV[i], ARGV[i + 1]) end
redis.call('EXPIRE', KEYS[1], ARGV[5])
redis.call('EXPIRE', KEYS[2], ARGV[5])
return 1
