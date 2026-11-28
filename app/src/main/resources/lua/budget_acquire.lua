-- 04 문서 3절. 공급사 하나의 토큰 버킷에서 토큰을 받는다.
-- KEYS[1] = budget:{<sid>}
-- ARGV = budgetClass, want, ratePerSec, burst, checkoutFloor
-- 반환: { granted, nowMs }
local t = redis.call('TIME')
local nowMs = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)

local budgetClass = ARGV[1]
local want = tonumber(ARGV[2])
local ratePerSec = tonumber(ARGV[3])
local burst = tonumber(ARGV[4])
local checkoutFloor = tonumber(ARGV[5])

local state = redis.call('HMGET', KEYS[1], 'tokens', 'updatedAtMs')
local tokens = tonumber(state[1])
local updatedAtMs = tonumber(state[2])
if tokens == nil or updatedAtMs == nil then
  tokens = burst
else
  local elapsedMs = math.max(0, nowMs - updatedAtMs)
  tokens = math.min(burst, tokens + elapsedMs / 1000 * ratePerSec)
end

local available
if budgetClass == 'CHECKOUT' then
  available = math.floor(tokens)
else
  available = math.max(0, math.floor(tokens - checkoutFloor))
end

local granted = math.min(want, available)
tokens = tokens - granted

redis.call('HSET', KEYS[1],
  'tokens', tostring(tokens),
  'updatedAtMs', tostring(nowMs),
  'ratePerSec', tostring(ratePerSec),
  'burst', tostring(burst),
  'checkoutFloor', tostring(checkoutFloor))
redis.call('EXPIRE', KEYS[1], 3600)

return { granted, nowMs }
