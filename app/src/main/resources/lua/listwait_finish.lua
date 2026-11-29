-- 소유자(token)이고 RUNNING일 때만 새 값과 TTL로 바꾼다. KEYS[1]=listwait 키, ARGV[1]=token, ARGV[2]=새 값, ARGV[3]=ttlMs
local v = redis.call('GET', KEYS[1])
if not v then return 0 end
local state, token = string.match(v, '^([^|]*)|([^|]*)|')
if state == 'RUNNING' and token == ARGV[1] then
  redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
  return 1
end
return 0
