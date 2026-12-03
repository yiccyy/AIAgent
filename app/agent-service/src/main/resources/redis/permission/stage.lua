-- 加载者身份与写入同一原子步骤校验，防止租约过期后继续覆盖新快照。
if redis.call('GET', KEYS[1]) ~= ARGV[1] then
    return 0
end
redis.call('SADD', KEYS[2], '@complete')
for i = 3, #ARGV do
    redis.call('SADD', KEYS[2], ARGV[i])
end
redis.call('PEXPIRE', KEYS[2], ARGV[2])
return 1
