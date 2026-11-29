-- 04 문서 3.1절. 공급사 하나의 토큰 버킷에서 토큰을 받는다. 앞에 budget_common.lua를 붙여 실행한다.
-- KEYS[1] = budget:{<sid>}
-- ARGV = budgetClass, want, permits, perMs, windowAligned, checkoutFloor, detailShare, listWaitShare
-- 반환: { granted, nowMs, effectivePermits, blockedUntilMs }
local budgetClass = ARGV[1]
local want = tonumber(ARGV[2])
local cfg = {
  permits = tonumber(ARGV[3]),
  perMs = tonumber(ARGV[4]),
  aligned = ARGV[5] == '1',
  checkoutFloor = tonumber(ARGV[6]),
  detailShare = tonumber(ARGV[7]),
  listWaitShare = tonumber(ARGV[8]),
}

local now = readNowMs()
local s = loadState(KEYS[1], cfg, now)
local burst, rate = shape(s.eff, cfg)
local caps = capsOf(burst, cfg)
normalize(s, burst, caps)
fill(s, now, rate, burst, caps, cfg)

local granted = 0
if now >= s.blockedUntilMs then
  granted = take(s, budgetClass, want)
end

saveState(KEYS[1], s, cfg, now, burst, rate)
return { granted, now, s.eff, s.blockedUntilMs }
