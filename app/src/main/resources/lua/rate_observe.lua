-- 07 문서 8절. 대상의 요금 유형별 마지막 관측과 비교해 간격 하나를 센다.
-- KEYS[1] = rate:{<pid>}:<sid>:<stayKey>
-- ARGV[1] = rateType, ARGV[2] = 지문, ARGV[3] = requestedAtMs, ARGV[4] = ttlSeconds, ARGV[5] = maxIntervals
-- 반환: {0} 건너뜀 | {1} 그 요금 유형의 첫 관측 | {2, changed(0|1), intervalMs} 간격 하나를 셈
local key = KEYS[1]
local field = 'f:' .. ARGV[1]
local fingerprint = ARGV[2]
local at = tonumber(ARGV[3])
local ttl = tonumber(ARGV[4])
local maxIntervals = tonumber(ARGV[5])

local last = redis.call('HGET', key, field)
if not last then
  redis.call('HSET', key, field, fingerprint .. '|' .. ARGV[3])
  redis.call('EXPIRE', key, ttl)
  return {1}
end

local sep = string.find(last, '|', 1, true)
local lastFingerprint = string.sub(last, 1, sep - 1)
local lastAt = tonumber(string.sub(last, sep + 1))
if lastAt >= at then
  return {0}
end

local changed = 0
if lastFingerprint ~= fingerprint then
  changed = 1
end
local interval = at - lastAt

local stats = redis.call('HMGET', key, 'n', 'c', 't')
local n = (tonumber(stats[1]) or 0) + 1
local c = (tonumber(stats[2]) or 0) + changed
local t = (tonumber(stats[3]) or 0) + interval
if n > maxIntervals then
  local factor = maxIntervals / n
  n = n * factor
  c = c * factor
  t = t * factor
end

redis.call('HSET', key,
  'n', string.format('%.17g', n),
  'c', string.format('%.17g', c),
  't', string.format('%.17g', t),
  field, fingerprint .. '|' .. ARGV[3])
redis.call('EXPIRE', key, ttl)
return {2, changed, interval}
