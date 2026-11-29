// 가상 숙소 이름, 지역 이름, 사진을 ID에서 결정적으로 만드는 순수 함수. 같은 ID는 늘 같은 결과다.
// 이름은 실제 숙소나 브랜드와 겹치지 않도록 흔한 우리말 조각만 조합한다.

export const ADJECTIVES = ['고요한', '푸른', '맑은', '아늑한', '햇살', '달빛', '은빛', '솔향', '잔잔한', '포근한',
  '청명한', '느린', '따스한', '싱그러운', '해오름', '노을빛', '새벽', '구름', '들꽃', '별빛',
  '단풍', '바람결', '초록', '하얀', '고운', '여름밤', '봄볕', '산들', '물안개', '윤슬'];
export const NOUNS = ['바다마을', '언덕', '정원', '숲길', '호수', '돌담', '등대', '골목', '나루', '온실',
  '마루', '초원', '강변', '꽃담', '다락', '샘터', '모래톱', '솔숲', '뜨락', '여울',
  '오솔길', '풍경', '쉼터', '바람길', '달무리'];
export const TYPES = ['호텔', '리조트', '한옥스테이', '펜션', '게스트하우스', '비즈니스 호텔'];
export const THEMES = ['sea', 'city', 'mountain', 'pool', 'hanok'];
const THEMES_BY_TYPE = {
  '호텔': ['city', 'sea', 'pool'],
  '리조트': ['sea', 'pool', 'mountain'],
  '한옥스테이': ['hanok', 'mountain'],
  '펜션': ['mountain', 'sea', 'pool'],
  '게스트하우스': ['city', 'sea', 'hanok'],
  '비즈니스 호텔': ['city'],
};
// 이름에 나오면 안 되는 실제 브랜드 조각. 시험이 이 목록으로 생성 결과를 검사한다.
export const FORBIDDEN_WORDS = ['신라', '롯데', '하얏트', '메리어트', '힐튼', '쉐라톤', '인터컨티넨탈', '파라다이스',
  '그랜드', '워커힐', '소노', '한화', '코오롱', '홀리데이', '노보텔', '아코르', '호텔스', '에어비앤비', '야놀자', '여기어때'];

const AREA_NAMES = ['바다마을', '구시가지', '달빛항', '솔바람골', '푸른나루', '해뜰녘', '은행나무길', '돌다리마을', '별빛언덕', '물빛호반',
  '새벽시장', '꽃내음골', '갈대섬', '종소리고개', '노을포구', '안개숲', '느티나무골', '이끼바위', '조약돌해변', '청보리밭',
  '풍등마을', '작은포구', '비단강', '억새언덕'];
const SUB_NAMES = ['중앙', '동쪽', '서쪽', '남쪽', '북쪽', '해안', '언덕', '역 앞', '호숫가', '골목길', '시장 옆', '숲 앞'];

// ID 끝의 번호(rg003 -> 3, rg001-s05 -> 5). 번호가 없으면 해시로 대신한다.
const idNumber = (id) => {
  const m = /(\d+)$/.exec(String(id));
  return m ? Number(m[1]) : hash(id, 'num');
};
// 번호로 목록을 돌며 고르고, 목록을 넘으면 "이름 2"처럼 붙여 번호가 다르면 이름도 다르게 한다.
const pick = (names, n) => `${names[n % names.length]}${n >= names.length ? ` ${Math.floor(n / names.length) + 1}` : ''}`;

// FNV-1a 32비트에 마무리 섞기를 더한다. 비슷한 ID도 값이 퍼진다.
export function hash(text, salt = '') {
  let h = 0x811c9dc5;
  for (const ch of `${salt}|${text}`) {
    h ^= ch.codePointAt(0);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  h ^= h >>> 15; h = Math.imul(h, 0x2c1b3c6d) >>> 0; h ^= h >>> 12;
  return h >>> 0;
}

export function fakeProperty(propertyId) {
  const id = String(propertyId);
  const type = TYPES[hash(id, 'type') % TYPES.length];
  const themes = THEMES_BY_TYPE[type];
  return {
    name: `${ADJECTIVES[hash(id, 'adj') % ADJECTIVES.length]} ${NOUNS[hash(id, 'noun') % NOUNS.length]} ${type}`,
    type,
    theme: themes[hash(id, 'theme') % themes.length],
  };
}

export const fakeName = (propertyId) => fakeProperty(propertyId).name;

export const fakeRegionName = (regionId) => pick(AREA_NAMES, idNumber(regionId));

// 하위 지역 ID는 "rg001-s02"처럼 지역 ID가 앞에 붙은 모양이거나 "s02" 한 조각이다.
export function fakeSubRegionName(subRegionId) {
  const id = String(subRegionId);
  const i = id.indexOf('-');
  const area = i > 0 ? `${fakeRegionName(id.slice(0, i))} ` : '';
  return `${area}${pick(SUB_NAMES, idNumber(id.slice(i + 1)))}`;
}

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

// 사진 대신 쓰는 단순한 일러스트. 차분한 색의 400x260 SVG 문자열이고 외부 자원은 쓰지 않는다.
export function photoSvg(propertyId) {
  const id = String(propertyId);
  const { theme } = fakeProperty(id);
  const hue = hash(id, 'hue') % 360;
  const j = (k, n) => hash(id, `j${k}`) % n;
  const night = theme === 'city';
  const top = night ? `hsl(${220 + (hue % 40)} 28% 14%)` : `hsl(${195 + (hue % 40)} 28% 76%)`;
  const bottom = night ? `hsl(${240 + (hue % 40)} 22% 30%)` : `hsl(${25 + (hue % 25)} 40% 86%)`;
  let shapes = '';
  if (theme === 'sea') {
    shapes = `<circle cx="${280 + j(1, 80)}" cy="${80 + j(2, 30)}" r="30" fill="#f6eed8"/>
      <rect y="150" width="400" height="110" fill="hsl(${200 + j(3, 20)} 28% 42%)"/>
      <path d="M0 170 Q50 158 100 170 T200 170 T300 170 T400 170 V190 H0Z" fill="hsl(${200 + j(3, 20)} 28% 54%)"/>
      <path d="M0 205 Q60 192 120 205 T240 205 T360 205 T480 205 V230 H0Z" fill="hsl(${205 + j(4, 20)} 26% 34%)"/>`;
  } else if (theme === 'city') {
    for (let i = 0; i < 9; i++) {
      const w = 34 + j(10 + i, 20);
      const h = 60 + j(30 + i, 110);
      const x = i * 46 - 6;
      shapes += `<rect x="${x}" y="${260 - h}" width="${w}" height="${h}" fill="hsl(${225 + j(50 + i, 30)} 22% ${9 + j(70 + i, 8)}%)"/>`;
      for (let r = 0; r < 4; r++) {
        if (j(100 + i * 4 + r, 3) > 0) shapes += `<rect x="${x + 8}" y="${260 - h + 12 + r * 22}" width="7" height="9" fill="#e8c77a"/>`;
      }
    }
    shapes += `<circle cx="${60 + j(5, 280)}" cy="46" r="14" fill="#efe6c8"/>`;
  } else if (theme === 'mountain') {
    shapes = `<circle cx="${60 + j(6, 90)}" cy="70" r="24" fill="#f3ead2"/>
      <path d="M-20 260 L110 90 L240 260Z" fill="hsl(${150 + j(7, 30)} 18% 46%)"/>
      <path d="M140 260 L290 70 L440 260Z" fill="hsl(${160 + j(8, 30)} 22% 34%)"/>
      <path d="M290 70 L262 108 L290 100 L312 112Z" fill="#f4f2ec"/>
      <rect y="222" width="400" height="38" fill="hsl(${120 + j(9, 20)} 20% 26%)"/>`;
  } else if (theme === 'pool') {
    shapes = `<rect y="120" width="400" height="140" fill="hsl(${35 + j(11, 20)} 30% 82%)"/>
      <rect x="40" y="150" width="320" height="90" rx="3" fill="hsl(${185 + j(12, 15)} 38% 56%)"/>
      <path d="M60 180 Q90 169 120 180 T180 180 T240 180 T300 180 T340 180" fill="none" stroke="#e9f1f1" stroke-width="3"/>
      <path d="M60 205 Q90 194 120 205 T180 205 T240 205 T300 205 T340 205" fill="none" stroke="#e9f1f1" stroke-width="3"/>
      <path d="M${300 + j(13, 40)} 120 v-38 a28 28 0 0 1 56 0Z" fill="hsl(${10 + j(14, 30)} 40% 58%)"/>`;
  } else {
    shapes = `<rect y="200" width="400" height="60" fill="hsl(${100 + j(15, 20)} 18% 38%)"/>
      <rect x="110" y="140" width="180" height="62" fill="#ece1cf"/>
      <rect x="185" y="160" width="30" height="42" fill="#6e5a46"/>
      <path d="M60 144 Q140 138 160 100 Q200 90 240 100 Q260 138 340 144 Q230 130 200 130 Q170 130 60 144Z" fill="#2c2a28"/>
      <rect x="96" y="150" width="208" height="8" fill="#3a3734"/>`;
  }
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 260" preserveAspectRatio="xMidYMid slice" role="img" aria-label="${esc(theme)}">
<defs><linearGradient id="g" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="${top}"/><stop offset="1" stop-color="${bottom}"/></linearGradient></defs>
<rect width="400" height="260" fill="url(#g)"/>${shapes}</svg>`;
}

// <img src>에 바로 넣을 수 있는 data URI. 외부 요청이 없다.
export const photoUri = (propertyId) => `data:image/svg+xml;charset=utf-8,${encodeURIComponent(photoSvg(propertyId))}`;
