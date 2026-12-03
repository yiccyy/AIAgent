-- 分页读取必须属于同一次完整更新，不能拼接不同版本的消息。
if redis.call('HGET', KEYS[1], 'generation') ~= ARGV[1] then return {} end
if redis.call('HGET', KEYS[1], 'valid') ~= '1' then return {} end
local result = {ARGV[1]}
local bytes = 0
for index = tonumber(ARGV[2]), tonumber(ARGV[3]) do
    local value = redis.call('LINDEX', KEYS[2], index)
    if not value then return {} end
    if bytes + #value > tonumber(ARGV[4]) then break end
    table.insert(result, value)
    bytes = bytes + #value
end
return result
