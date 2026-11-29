-- 소유자(token)일 때만 새 값과 TTL로 바꾼다. KEYS[1]=flight 키, ARGV[1]=token, ARGV[2]=새 값, ARGV[3]=ttlMs
-- 반환: 1(바꿈) | 0(키가 없거나 token이 다름). 남이 다시 잡은 키는 건드리지 않는다.
local v = redis.call('GET', KEYS[1])
if not v then return 0 end
local token = string.match(v, '^[^|]*|([^|]*)|')
if token == ARGV[1] then
  redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
  return 1
end
return 0
