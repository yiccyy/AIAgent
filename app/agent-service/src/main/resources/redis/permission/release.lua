-- 只释放自己持有的加载权，迟到请求不能删除其他实例的新租约。
if redis.call('GET', KEYS[1]) == ARGV[1] then
    return redis.call('DEL', KEYS[1])
end
return 0
