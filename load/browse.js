// 탐색 부하 스크립트(08 문서 3절). 설정은 환경 변수로 받는다.
//
//   BASE_URL, SEED, PROPERTIES, REGIONS, LIST_RPS, SHAPE, REGION_ZIPF, COMBO_ZIPF,
//   STAY_UNIVERSE, SCROLL_MEAN, CHECKOUT_RATIO, DURATION
//
// 실행 예: k6 run --summary-export results/k6-summary.json -e BASE_URL=http://localhost:8080 load/browse.js
//
// 가상 사용자 한 명(= 반복 한 번)이 지역과 조합을 고르고, 리스트를 스크롤하고, 확률적으로 결제 확인을 부른다.
// LIST_RPS는 사용자의 도착 수가 아니라 첫 페이지 요청의 초당 도착 수다. 사용자 한 명은 평균 SCROLL_MEAN 페이지를 보므로
// 전체 리스트 요청은 LIST_RPS × SCROLL_MEAN에 가깝다.

import http from 'k6/http';
import { sleep, check } from 'k6';
import { Counter } from 'k6/metrics';
import { arrivalRate, rateUnitSec, buildStayUniverse, zipfCdf, pickIndex, parseDurationSec, regionId } from './lib.js';

const env = (name, fallback) => (__ENV[name] !== undefined && __ENV[name] !== '' ? __ENV[name] : fallback);

const BASE_URL = env('BASE_URL', 'http://localhost:8080');
const SEED = parseInt(env('SEED', '20261129'), 10);
const REGIONS = parseInt(env('REGIONS', '40'), 10);
const LIST_RPS = parseFloat(env('LIST_RPS', '1'));
const SHAPE = env('SHAPE', 'constant');
const REGION_ZIPF = parseFloat(env('REGION_ZIPF', '1.0'));
const COMBO_ZIPF = parseFloat(env('COMBO_ZIPF', '1.2'));
const STAY_UNIVERSE = parseInt(env('STAY_UNIVERSE', '200'), 10);
const SCROLL_MEAN = parseFloat(env('SCROLL_MEAN', '3'));
const CHECKOUT_RATIO = parseFloat(env('CHECKOUT_RATIO', '0.01'));
const DURATION = env('DURATION', '1m');
const REGION_PREFIX = env('REGION_PREFIX', 'rg');

const durationSec = parseDurationSec(DURATION);
const regionCdf = zipfCdf(REGIONS, REGION_ZIPF);
const comboCdf = zipfCdf(STAY_UNIVERSE, COMBO_ZIPF);
const universe = buildStayUniverse(SEED, STAY_UNIVERSE, new Date());

const quoteResults = new Counter('browse_quote_results');

// 도착 모양. constant는 일정한 도착 수. burst:<배수>:<도달 초>:<유지 초>는
// 기본 도착 수로 시작해(전체의 1/4 또는 최대 30초) <도달 초> 동안 배수까지 올리고 <유지 초> 동안 유지한 뒤
// <도달 초> 동안 내려와 남은 시간을 기본 도착 수로 보낸다.
function buildScenario() {
  const unit = rateUnitSec(LIST_RPS); // 소수 도착 수를 정수 rate로 담으려고 timeUnit을 늘린다
  const rate = (rps) => arrivalRate(rps, unit);
  const base = {
    timeUnit: `${unit}s`,
    preAllocatedVUs: Math.ceil(LIST_RPS * 10) + 10,
    exec: 'browse',
  };
  if (SHAPE === 'constant') {
    return { ...base, executor: 'constant-arrival-rate', rate: rate(LIST_RPS), duration: DURATION, maxVUs: Math.ceil(LIST_RPS * 60) + 50 };
  }
  const m = SHAPE.match(/^burst:([0-9.]+):(\d+):(\d+)$/);
  if (!m) throw new Error(`SHAPE를 알 수 없음: ${SHAPE}`);
  const mult = parseFloat(m[1]);
  const reach = parseInt(m[2], 10);
  const hold = parseInt(m[3], 10);
  const pre = Math.min(30, Math.floor(durationSec / 4));
  const post = durationSec - pre - 2 * reach - hold;
  if (post < 0) throw new Error(`DURATION(${durationSec}초)이 burst 모양(${pre + 2 * reach + hold}초)보다 짧음`);
  return {
    ...base,
    executor: 'ramping-arrival-rate',
    startRate: rate(LIST_RPS),
    stages: [
      { target: rate(LIST_RPS), duration: `${pre}s` },
      { target: rate(LIST_RPS * mult), duration: `${reach}s` },
      { target: rate(LIST_RPS * mult), duration: `${hold}s` },
      { target: rate(LIST_RPS), duration: `${reach}s` },
      { target: rate(LIST_RPS), duration: `${post}s` },
    ],
    maxVUs: Math.ceil(LIST_RPS * mult * 60) + 50,
  };
}

export const options = {
  scenarios: { browse: buildScenario() },
  // 결제 확인은 확인하지 못했을 때 503으로 답한다. 실패가 아니다.
  noConnectionReuse: false,
};

function randomHex(n) {
  let s = '';
  for (let i = 0; i < n; i++) s += Math.floor(Math.random() * 16).toString(16);
  return s;
}

// 페이지 수는 평균이 SCROLL_MEAN인 기하 분포(최소 1)
function pickPages() {
  const stop = 1 / Math.max(SCROLL_MEAN, 1);
  let pages = 1;
  while (Math.random() >= stop && pages < 200) pages++;
  return pages;
}

function pause(minSec, maxSec) {
  sleep(minSec + Math.random() * (maxSec - minSec));
}

export function browse() {
  const clientId = `u${__VU}-${__ITER}`;
  const region = regionId(pickIndex(regionCdf), REGION_PREFIX);
  const stay = universe[pickIndex(comboCdf)];
  const pages = pickPages();
  const seen = [];
  let cursor = null;

  for (let page = 0; page < pages; page++) {
    let url = `${BASE_URL}/api/properties?region=${region}&checkin=${stay.checkin}&nights=${stay.nights}` +
      `&adults=${stay.adults}&children=${stay.children}`;
    if (cursor) url += `&cursor=${encodeURIComponent(cursor)}`;
    const res = http.get(url, {
      headers: { 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16), 'X-Debug-Option': 'true' },
      tags: { name: 'list' },
    });
    if (!check(res, { 'list 200': (r) => r.status === 200 })) return;
    const body = res.json();
    for (const item of body.items || []) {
      if (item.price && item.price.optionId) seen.push(item);
    }
    cursor = body.nextCursor;
    if (!cursor) break;
    if (page < pages - 1) pause(0.5, 2);
  }

  if (seen.length > 0 && Math.random() < CHECKOUT_RATIO) {
    pause(5, 30);
    const item = seen[Math.floor(Math.random() * seen.length)];
    const res = http.post(`${BASE_URL}/api/checkout/quote`, JSON.stringify({
      supplierId: item.price.supplierId,
      propertyId: item.propertyId,
      roomTypeId: item.price.roomTypeId,
      optionId: item.price.optionId,
      rateType: item.price.rateType,
      checkin: stay.checkin,
      nights: stay.nights,
      adults: stay.adults,
      children: stay.children,
      displayedTotalMinor: item.price.totalMinor,
    }), {
      headers: { 'Content-Type': 'application/json', 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16) },
      tags: { name: 'quote' },
      responseCallback: http.expectedStatuses(200, 503),
    });
    const result = res.status === 200 || res.status === 503 ? res.json().result : 'ERROR';
    quoteResults.add(1, { result });
  }
}
