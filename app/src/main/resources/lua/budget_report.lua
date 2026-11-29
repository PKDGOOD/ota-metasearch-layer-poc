-- 04 문서 3.2절. 공급사가 한도 초과나 차단을 알렸을 때 실효 한도를 낮추고 차단을 기록한다.
-- 앞에 budget_common.lua를 붙여 실행한다.
-- KEYS[1] = budget:{<sid>}
-- ARGV = signal("THROTTLED" | "BLOCKED"), untilMs, permits, perMs, windowAligned,
--        minRatio, recoverStepRatio, recoverIntervalMs, cooldownMs, defaultBlockMs
-- 반환: { effectivePermits, blockedUntilMs, nowMs, lowered }
local signal = ARGV[1]
local untilMs = tonumber(ARGV[2])
local cooldownMs = tonumber(ARGV[9])
local defaultBlockMs = tonumber(ARGV[10])
-- 칸은 아래에서 모두 0으로 두므로 결제 최소치와 몫은 쓰지 않는다.
local cfg = {
  permits = tonumber(ARGV[3]),
  perMs = tonumber(ARGV[4]),
  aligned = ARGV[5] == '1',
  checkoutFloor = 0,
  detailShare = 0,
  listWaitShare = 0,
  minRatio = tonumber(ARGV[6]),
  recoverStepRatio = tonumber(ARGV[7]),
  recoverIntervalMs = tonumber(ARGV[8]),
}

local now = readNowMs()
local s = loadState(KEYS[1], cfg, now)
recover(s, now, cfg)

local lowered = 0
if now - s.decreasedAtMs >= cooldownMs then
  local lowerTo = math.min(s.eff, math.max(minPermitsOf(cfg), math.floor(s.eff / 2)))
  if lowerTo < s.eff then
    s.eff = lowerTo
    s.decreasedAtMs = now
    lowered = 1
  end
end

-- 공급사가 방금 거절했으므로 쌓인 토큰을 곧바로 쓰지 않는다.
s.C, s.D, s.L, s.B, s.pool = 0, 0, 0, 0, 0
s.updatedAtMs = now

if signal == 'BLOCKED' then
  local untilAt = untilMs > 0 and untilMs or (now + defaultBlockMs)
  s.blockedUntilMs = math.max(s.blockedUntilMs, untilAt)
end
s.cleanSinceMs = math.max(now, s.blockedUntilMs)

local burst, rate = shape(s.eff, cfg)
saveState(KEYS[1], s, cfg, now, burst, rate)
return { s.eff, s.blockedUntilMs, now, lowered }
