// 탐색 부하 스크립트(08 문서 3절). 설정은 환경 변수로 받는다.
//
//   BASE_URL, SEED, PROPERTIES, REGIONS, LIST_RPS, SHAPE, REGION_ZIPF, COMBO_ZIPF,
//   STAY_UNIVERSE, SCROLL_MEAN, CHECKOUT_RATIO, DURATION
//   2단계(08 문서 3.1): DETAIL_RATIO, DWELL_MEAN, REPOLL, PARTNER_RATIO, FILTER_CHANGE_RATIO, SCROLL_DIST,
//   DETAIL_ONLY_RPS, DETAIL_ONLY_USERS, DETAIL_ONLY_SHAPE, DETAIL_ONLY_TARGET
//   (SUB_REGION_MAX: 필터가 고를 하위 지역 번호의 상한. 기본 1. 08 문서에 없는 보조 변수)
//
// 실행 예: k6 run --summary-export results/k6-summary.json -e BASE_URL=http://localhost:8080 load/browse.js
//
// 가상 사용자 한 명(= 반복 한 번)이 지역과 조합을 고르고, 리스트를 스크롤하고, 확률적으로 결제 확인을 부른다.
// LIST_RPS는 사용자의 도착 수가 아니라 첫 페이지 요청의 초당 도착 수다. 사용자 한 명은 평균 SCROLL_MEAN 페이지를 보므로
// 전체 리스트 요청은 LIST_RPS × SCROLL_MEAN에 가깝다.

import http from 'k6/http';
import { sleep, check } from 'k6';
import { Counter } from 'k6/metrics';
import exec from 'k6/execution';
import {
  arrivalRate, rateUnitSec, buildStayUniverse, zipfCdf, pickIndex, parseDurationSec, regionId,
  dwellDraw, nextRepoll, listedHeader, pickRoom, pickRefreshed, pickPartnerProperties, partnerStay, partnerRps,
  pickFilter, filterQuery, pageBucket,
} from './lib.js';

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
const PROPERTIES = parseInt(env('PROPERTIES', '5000'), 10);
const DETAIL_RATIO = parseFloat(env('DETAIL_RATIO', '0'));
const DWELL_MEAN = env('DWELL_MEAN', '2m');
const REPOLL = env('REPOLL', '30s');
const PARTNER_RATIO = parseFloat(env('PARTNER_RATIO', '0'));
const FILTER_CHANGE_RATIO = parseFloat(env('FILTER_CHANGE_RATIO', '0'));
const SCROLL_DIST = env('SCROLL_DIST', 'geometric');
const DETAIL_ONLY_RPS = parseFloat(env('DETAIL_ONLY_RPS', '0'));
const DETAIL_ONLY_USERS = parseInt(env('DETAIL_ONLY_USERS', '0'), 10);
const DETAIL_ONLY_SHAPE = env('DETAIL_ONLY_SHAPE', 'constant');
const DETAIL_ONLY_TARGET = env('DETAIL_ONLY_TARGET', 'spread');
const SUB_REGION_MAX = parseInt(env('SUB_REGION_MAX', '1'), 10);

const durationSec = parseDurationSec(DURATION);
const regionCdf = zipfCdf(REGIONS, REGION_ZIPF);
const comboCdf = zipfCdf(STAY_UNIVERSE, COMBO_ZIPF);
const universe = buildStayUniverse(SEED, STAY_UNIVERSE, new Date());

const quoteResults = new Counter('browse_quote_results');
const listShortPages = new Counter('list_short_pages');
const listDuplicates = new Counter('list_duplicates');

const dwellMeanMs = parseDurationSec(DWELL_MEAN) * 1000;
const repollMs = parseDurationSec(REPOLL) * 1000;
const runMs = durationSec * 1000;
const PAGE_SIZE = 20;

// 도착 모양. constant는 일정한 도착 수. burst:<배수>:<도달 초>:<유지 초>는
// 기본 도착 수로 시작해(전체의 1/4 또는 최대 30초) <도달 초> 동안 배수까지 올리고 <유지 초> 동안 유지한 뒤
// <도달 초> 동안 내려와 남은 시간을 기본 도착 수로 보낸다.
// vuSeconds는 사용자 한 명이 VU를 잡는 시간의 어림이다. 상세에 머무는 사용자가 VU를 수 분씩 잡으므로 maxVUs에 반영한다.
function buildScenario(rps, shape, execName, vuSeconds = 60) {
  const unit = rateUnitSec(rps); // 소수 도착 수를 정수 rate로 담으려고 timeUnit을 늘린다
  const rate = (r) => arrivalRate(r, unit);
  const vus = (mult) => Math.ceil(rps * mult * vuSeconds * 2) + 50;
  const base = {
    timeUnit: `${unit}s`,
    preAllocatedVUs: Math.ceil(rps * 10) + 10,
    exec: execName,
  };
  if (shape === 'constant') {
    return { ...base, executor: 'constant-arrival-rate', rate: rate(rps), duration: DURATION, maxVUs: Math.max(Math.ceil(rps * 60) + 50, vus(1)) };
  }
  const m = shape.match(/^burst:([0-9.]+):(\d+):(\d+)$/);
  if (!m) throw new Error(`SHAPE를 알 수 없음: ${shape}`);
  const mult = parseFloat(m[1]);
  const reach = parseInt(m[2], 10);
  const hold = parseInt(m[3], 10);
  const pre = Math.min(30, Math.floor(durationSec / 4));
  const post = durationSec - pre - 2 * reach - hold;
  if (post < 0) throw new Error(`DURATION(${durationSec}초)이 burst 모양(${pre + 2 * reach + hold}초)보다 짧음`);
  return {
    ...base,
    executor: 'ramping-arrival-rate',
    startRate: rate(rps),
    stages: [
      { target: rate(rps), duration: `${pre}s` },
      { target: rate(rps * mult), duration: `${reach}s` },
      { target: rate(rps * mult), duration: `${hold}s` },
      { target: rate(rps), duration: `${reach}s` },
      { target: rate(rps), duration: `${post}s` },
    ],
    maxVUs: Math.max(Math.ceil(rps * mult * 60) + 50, vus(mult)),
  };
}

function buildScenarios() {
  const dwellSec = Math.min(dwellMeanMs / 1000, durationSec);
  const scenarios = {
    browse: buildScenario(LIST_RPS, SHAPE, 'browse', 10 + DETAIL_RATIO * (dwellSec + 10)),
  };
  if (PARTNER_RATIO > 0) {
    scenarios.partner = buildScenario(partnerRps(LIST_RPS, SCROLL_MEAN, PARTNER_RATIO), SHAPE, 'partner', 5);
  }
  if (DETAIL_ONLY_RPS > 0 && DETAIL_ONLY_USERS > 0) {
    throw new Error('DETAIL_ONLY_RPS와 DETAIL_ONLY_USERS는 둘 중 하나만 쓴다');
  }
  if (DETAIL_ONLY_RPS > 0) {
    scenarios.detailOnly = buildScenario(DETAIL_ONLY_RPS, DETAIL_ONLY_SHAPE, 'detailOnly', dwellSec + 5);
  } else if (DETAIL_ONLY_USERS > 0) {
    scenarios.detailOnly = { executor: 'constant-vus', vus: DETAIL_ONLY_USERS, duration: DURATION, exec: 'detailOnly' };
  }
  return scenarios;
}

export const options = {
  scenarios: buildScenarios(),
  // 결제 확인은 확인하지 못했을 때 503으로 답한다. 실패가 아니다.
  noConnectionReuse: false,
  // page 태그별 p95가 요약에 나오게 하는 임계값(늘 통과한다)
  thresholds: {
    'http_req_duration{name:list,page:1}': ['p(95)>=0'],
    'http_req_duration{name:list,page:2-10}': ['p(95)>=0'],
    'http_req_duration{name:list,page:11+}': ['p(95)>=0'],
  },
};

function randomHex(n) {
  let s = '';
  for (let i = 0; i < n; i++) s += Math.floor(Math.random() * 16).toString(16);
  return s;
}

// 페이지 수. geometric은 평균이 SCROLL_MEAN인 기하 분포(최소 1), fixed는 모두 SCROLL_MEAN 페이지.
function pickPages() {
  if (SCROLL_DIST === 'fixed') return Math.max(1, Math.round(SCROLL_MEAN));
  const stop = 1 / Math.max(SCROLL_MEAN, 1);
  let pages = 1;
  while (Math.random() >= stop && pages < 200) pages++;
  return pages;
}

function pause(minSec, maxSec) {
  sleep(minSec + Math.random() * (maxSec - minSec));
}

const remainingMs = () => Math.max(0, runMs - exec.instance.currentTestRunDuration);

function stayQuery(stay) {
  return `checkin=${stay.checkin}&nights=${stay.nights}&adults=${stay.adults}&children=${stay.children}`;
}

function getDetail(propertyId, stay, clientId, screenId, listedValue) {
  const headers = { 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16) };
  if (screenId) headers['X-Debug-Screen'] = screenId;
  if (listedValue) headers['X-Debug-Listed'] = listedValue;
  const res = http.get(`${BASE_URL}/api/properties/${propertyId}?${stayQuery(stay)}`, { headers, tags: { name: 'detail' } });
  const ok = check(res, { 'detail 200': (r) => r.status === 200 });
  return ok ? res.json() : null;
}

// 상세 화면 하나에 머문다(08 문서 3.1의 5). 첫 요청은 이미 보냈고, 머무는 시간 D 동안 REPOLL마다 같은 화면 ID로 다시 부른다.
// X-Debug-Listed는 첫 요청에만 붙는다. 머무름의 마감은 벽시계로 잡고 응답 시간도 머무름에 든다. 남은 시간이 REPOLL보다 짧으면 남은 시간만큼 쉬고 끝난다. 마지막으로 받은 응답과, 남은 실행 시간 때문에 잘렸는지를 돌려준다.
function dwell(propertyId, stay, clientId, screenId, first) {
  let screen = first;
  const draw = dwellDraw(dwellMeanMs, remainingMs());
  const deadline = Date.now() + draw.ms;
  for (;;) {
    const step = nextRepoll(deadline, Date.now(), repollMs);
    if (step.sleepMs > 0) sleep(step.sleepMs / 1000);
    if (!step.poll) return { screen, truncated: draw.truncated };
    screen = getDetail(propertyId, stay, clientId, screenId, null) || screen;
  }
}

function quoteBody(choice, stay) {
  return JSON.stringify({
    supplierId: choice.supplierId,
    propertyId: choice.propertyId,
    roomTypeId: choice.roomTypeId,
    optionId: choice.optionId,
    rateType: choice.rateType,
    checkin: stay.checkin,
    nights: stay.nights,
    adults: stay.adults,
    children: stay.children,
    displayedTotalMinor: choice.totalMinor,
  });
}

// 결제 확인 한 번. 결과 본문을 돌려준다(오류면 null).
function postQuote(choice, stay, clientId, screenId, attempt) {
  const headers = { 'Content-Type': 'application/json', 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16) };
  if (screenId) headers['X-Debug-Screen'] = screenId;
  const res = http.post(`${BASE_URL}/api/checkout/quote`, quoteBody(choice, stay), {
    headers,
    tags: { name: 'quote' },
    responseCallback: http.expectedStatuses(200, 503),
  });
  const body = res.status === 200 || res.status === 503 ? res.json() : null;
  quoteResults.add(1, { result: body ? body.result : 'ERROR', attempt: String(attempt) });
  return body;
}

export function browse() {
  const clientId = `u${__VU}-${__ITER}`;
  const region = regionId(pickIndex(regionCdf), REGION_PREFIX);
  const stay = universe[pickIndex(comboCdf)];
  const pages = pickPages();
  const seen = [];
  let cursor = null;
  let filter = null;
  let pageInScroll = 0;
  let received = new Set();

  for (let page = 0; page < pages; page++) {
    if (page > 0 && FILTER_CHANGE_RATIO > 0 && Math.random() < FILTER_CHANGE_RATIO) {
      filter = pickFilter(region, SUB_REGION_MAX);
      cursor = null;
      pageInScroll = 0;
      received = new Set();
    }
    pageInScroll++;
    let url = `${BASE_URL}/api/properties?region=${region}&${stayQuery(stay)}${filterQuery(filter)}`;
    if (cursor) url += `&cursor=${encodeURIComponent(cursor)}`;
    const res = http.get(url, {
      headers: { 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16), 'X-Debug-Option': 'true' },
      tags: { name: 'list', page: pageBucket(pageInScroll) },
    });
    if (!check(res, { 'list 200': (r) => r.status === 200 })) return;
    const receivedAt = Date.now();
    const body = res.json();
    const items = body.items || [];
    if (body.nextCursor && items.length < PAGE_SIZE) listShortPages.add(1);
    for (const item of items) {
      if (received.has(item.propertyId)) listDuplicates.add(1);
      received.add(item.propertyId);
      if (item.price && item.price.optionId) seen.push({ ...item, receivedAt });
    }
    cursor = body.nextCursor;
    if (!cursor) break;
    if (page < pages - 1) pause(0.5, 2);
  }

  if (seen.length === 0) return;
  if (DETAIL_RATIO <= 0) {
    if (Math.random() < CHECKOUT_RATIO) legacyCheckout(seen, stay, clientId);
    return;
  }
  if (Math.random() >= DETAIL_RATIO) return;
  detailFlow(seen[Math.floor(Math.random() * seen.length)], stay, clientId);
}

// 1단계의 결제 확인 흐름(08 문서 3의 3): 리스트 응답의 가격으로 바로 부른다.
function legacyCheckout(seen, stay, clientId) {
  pause(5, 30);
  const item = seen[Math.floor(Math.random() * seen.length)];
  const choice = {
    supplierId: item.price.supplierId, propertyId: item.propertyId, roomTypeId: item.price.roomTypeId,
    optionId: item.price.optionId, rateType: item.price.rateType, totalMinor: item.price.totalMinor,
  };
  postQuote(choice, stay, clientId, null, 1);
}

// 상세 열기, 머물기, 객실 고르기, 결제 확인, 실패하면 refreshed로 한 번 더(08 문서 3.1의 4 ~ 7)
function detailFlow(item, stay, clientId) {
  pause(1, 5);
  const screenId = randomHex(16);
  const listed = listedHeader(item.price, Date.now() - item.receivedAt);
  const first = getDetail(item.propertyId, stay, clientId, screenId, listed);
  if (!first) return;
  const { screen, truncated } = dwell(item.propertyId, stay, clientId, screenId, first);
  if (truncated) return; // 잘린 머무름 뒤에는 결제 확인을 보내지 않는다(08 문서 3.1의 6)
  if (Math.random() >= Math.min(1, CHECKOUT_RATIO / DETAIL_RATIO)) return;
  const choice = pickRoom(screen);
  if (!choice) return;
  const result = postQuote(choice, stay, clientId, screenId, 1);
  if (!result || (result.result !== 'CHANGED' && result.result !== 'SOLD_OUT')) return;
  const retry = pickRefreshed(result.refreshed, choice.roomTypeId);
  if (!retry) return;
  pause(2, 10);
  postQuote(retry, stay, clientId, screenId, 2);
}

export function partner() {
  const stay = partnerStay(new Date());
  const clientId = `partner-${exec.scenario.iterationInTest % 10}`;
  const res = http.post(`${BASE_URL}/api/partner/availability`, JSON.stringify({
    propertyIds: pickPartnerProperties(PROPERTIES),
    ...stay,
  }), {
    headers: { 'Content-Type': 'application/json', 'X-Client-Id': clientId, 'X-Request-Id': randomHex(16) },
    tags: { name: 'partner' },
  });
  check(res, { 'partner 200': (r) => r.status === 200 });
}

// 리스트 없이 상세만 연다. 화면 ID와 listed 헤더를 붙이지 않는다(대조용 기록을 남기지 않는다).
export function detailOnly() {
  const clientId = `d${__VU}-${__ITER}`;
  const propertyId = DETAIL_ONLY_TARGET === 'hot'
    ? 'p000000'
    : `p${String(Math.floor(Math.random() * PROPERTIES)).padStart(6, '0')}`;
  const stay = DETAIL_ONLY_TARGET === 'hot' ? universe[0] : universe[pickIndex(comboCdf)];
  const first = getDetail(propertyId, stay, clientId, null, null);
  if (first) dwell(propertyId, stay, clientId, null, first);
}
