-- 소유자(token)이고 RUNNING일 때만 TTL을 늘린다. KEYS[1]=flight 키, ARGV[1]=token, ARGV[2]=leaseMs
-- 반환: 1(연장함) | 0(키가 없거나 token이 다르거나 이미 끝남)
local v = redis.call('GET', KEYS[1])
if not v then return 0 end
local state, token = string.match(v, '^([^|]*)|([^|]*)|')
if state == 'RUNNING' and token == ARGV[1] then
  redis.call('PEXPIRE', KEYS[1], ARGV[2])
  return 1
end
return 0
