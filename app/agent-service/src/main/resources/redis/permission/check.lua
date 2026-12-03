-- 1、检查完整集合标记；2、检查全部目标；3、不延长有效期，区分未加载与明确无权限。
if redis.call('SISMEMBER', KEYS[1], '@complete') == 0 then
    return -1
end
for _, appId in ipairs(ARGV) do
    if redis.call('SISMEMBER', KEYS[1], appId) == 0 then
        return 0
    end
end
return 1
