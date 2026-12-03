-- 暂存批次写入和设置过期时间一起完成，进程中断也不会留下永久临时键。
for i = 2, #ARGV do redis.call('RPUSH', KEYS[1], ARGV[i]) end
redis.call('EXPIRE', KEYS[1], ARGV[1])
return redis.call('LLEN', KEYS[1])
