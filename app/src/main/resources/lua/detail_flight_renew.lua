-- 소유자(token)이고 RUNNING일 때만 TTL을 늘린다.
-- KEYS[1]=flight 키, ARGV[1]=token, ARGV[2]=leaseMs, ARGV[3]=earlyReason ("-" 또는 "NO_BUDGET")
-- earlyReason이 "-"가 아니면 RUNNING인 채로 reason 필드만 바꾼다(이른 결과). "-"면 reason은 그대로 둔다.
-- 반환: 1(연장함) | 0(키가 없거나 token이 다르거나 이미 끝남)
local v = redis.call('GET', KEYS[1])
if not v then return 0 end
local state, token = string.match(v, '^([^|]*)|([^|]*)|')
if state == 'RUNNING' and token == ARGV[1] then
  local early = ARGV[3]
  if early and early ~= '-' then
    local head = string.match(v, '^(.*)|[^|]*$')
    redis.call('SET', KEYS[1], head .. '|' .. early, 'PX', ARGV[2])
  else
    redis.call('PEXPIRE', KEYS[1], ARGV[2])
  end
  return 1
end
return 0
