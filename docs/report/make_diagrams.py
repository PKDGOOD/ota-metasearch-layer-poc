"""보고서용 구조도 세 장을 SVG로 만든다. 표준 라이브러리만 쓴다."""
from pathlib import Path
from xml.sax.saxutils import escape

OUT = Path(__file__).parent
INK = "#191919"
INK2 = "#666666"
LINE = "#8a8a8a"
BLUE = "#257de0"     # 저장소만 쓰는 길
ORANGE = "#f47230"   # 공급사를 부르는 길
BLUE_BG = "#eaf2fc"
ORANGE_BG = "#fdeee6"
GRAY_BG = "#f4f4f4"


class Svg:
    def __init__(self, w, h, title):
        self.w, self.h = w, h
        self.parts = [
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" '
            f'font-family="sans-serif" role="img" aria-label="{escape(title)}">',
            f"<title>{escape(title)}</title>",
            "<defs>"
            + "".join(
                f'<marker id="arr-{n}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" '
                f'orient="auto-start-reverse"><path d="M0,0 L10,5 L0,10 z" fill="{c}"/></marker>'
                for n, c in (("ink", INK2), ("blue", BLUE), ("orange", ORANGE))
            )
            + "</defs>",
            f'<rect x="0" y="0" width="{w}" height="{h}" fill="#ffffff"/>',
        ]

    def text(self, x, y, s, size=13, color=INK, anchor="middle", weight="normal"):
        self.parts.append(
            f'<text x="{x}" y="{y}" font-size="{size}" fill="{color}" text-anchor="{anchor}" '
            f'font-weight="{weight}">{escape(s)}</text>'
        )

    def lines(self, x, y, rows, size=13, color=INK, anchor="middle", gap=None, weight="normal"):
        gap = gap or size + 5
        for i, s in enumerate(rows):
            self.text(x, y + i * gap, s, size, color, anchor, weight if i == 0 else "normal")

    def box(self, x, y, w, h, rows, fill=GRAY_BG, stroke=LINE, size=13, dash=False, first_bold=True, rx=8):
        d = ' stroke-dasharray="5 4"' if dash else ""
        self.parts.append(
            f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{rx}" fill="{fill}" stroke="{stroke}" stroke-width="1.5"{d}/>'
        )
        gap = size + 6
        top = y + h / 2 - (len(rows) - 1) * gap / 2 + size * 0.35
        for i, s in enumerate(rows):
            self.text(x + w / 2, top + i * gap, s, size if i == 0 else size - 1,
                      INK if i == 0 else INK2, "middle", "bold" if (i == 0 and first_bold) else "normal")

    def diamond(self, cx, cy, w, h, rows, stroke=LINE, size=12):
        pts = f"{cx},{cy - h / 2} {cx + w / 2},{cy} {cx},{cy + h / 2} {cx - w / 2},{cy}"
        self.parts.append(f'<polygon points="{pts}" fill="#ffffff" stroke="{stroke}" stroke-width="1.5"/>')
        gap = size + 4
        top = cy - (len(rows) - 1) * gap / 2 + size * 0.35
        for i, s in enumerate(rows):
            self.text(cx, top + i * gap, s, size)

    def path(self, pts, color="ink", dash=False, width=1.8, arrow=True):
        c = {"ink": INK2, "blue": BLUE, "orange": ORANGE}[color]
        d = "M" + " L".join(f"{x},{y}" for x, y in pts)
        da = ' stroke-dasharray="6 4"' if dash else ""
        m = f' marker-end="url(#arr-{color})"' if arrow else ""
        self.parts.append(f'<path d="{d}" fill="none" stroke="{c}" stroke-width="{width}"{da}{m}/>')

    def raw(self, s):
        self.parts.append(s)

    def save(self, name):
        self.parts.append("</svg>")
        (OUT / name).write_text("\n".join(self.parts) + "\n", encoding="utf-8")


def architecture():
    s = Svg(1000, 690, "구조: 조회와 수집을 나누고, 공급사를 부르는 길은 게이트웨이 하나")
    s.text(30, 34, "구조: 조회와 수집을 나누고, 공급사를 부르는 길은 게이트웨이 하나", 18, anchor="start", weight="bold")

    # 공급사 쪽 영역
    s.raw(f'<rect x="650" y="178" width="330" height="420" rx="12" fill="{ORANGE_BG}" fill-opacity="0.45" '
          f'stroke="{ORANGE}" stroke-width="1.5" stroke-dasharray="8 5"/>')
    s.text(815, 200, "공급사 쪽 (게이트웨이로만 들어온다)", 13, ORANGE, weight="bold")

    # 사람 트래픽
    s.text(30, 70, "사람 트래픽", 13, INK2, anchor="start")
    s.box(40, 82, 300, 64, ["리스트 · 상세 · 서버 간 조회", "탐색 화면"], fill=BLUE_BG, stroke=BLUE)
    s.box(715, 82, 200, 64, ["결제 확인", "quote"], fill=ORANGE_BG, stroke=ORANGE)

    # 저장소, 이벤트
    s.box(40, 262, 300, 76, ["가격 저장소 (Redis)", "리스트·정렬·상세가 같은 값을 읽음"], fill=BLUE_BG, stroke=BLUE)
    s.box(415, 270, 190, 60, ["관측 이벤트 (Kafka)", "반영기만 저장소에 씀"])

    # 게이트웨이와 예산
    s.box(680, 215, 270, 150, [], fill="#ffffff", stroke=ORANGE)
    s.text(815, 240, "게이트웨이 + 공급사별 예산", 14, weight="bold")
    s.text(815, 260, "토큰 버킷을 등급별 칸으로 나눔", 12, INK2)
    cells = ["CHECKOUT", "DETAIL", "LIST_WAIT", "BACKGROUND"]
    cw = 60
    for i, c in enumerate(cells):
        x = 692 + i * (cw + 3)
        s.raw(f'<rect x="{x}" y="274" width="{cw}" height="34" rx="4" fill="{ORANGE_BG}" stroke="{ORANGE}" stroke-width="1"/>')
        s.text(x + cw / 2, 295, c, 9.5)
    s.text(815, 328, "우선순위 CHECKOUT > … > BACKGROUND", 11.5, INK2)
    s.text(815, 348, "한도 초과·차단 신호로 실효 한도를 낮춤", 11.5, INK2)

    # 어댑터, 공급사
    s.box(680, 410, 130, 60, ["어댑터 · 방언 A", "묶음 조회, 버전"], fill="#ffffff", stroke=LINE, size=12)
    s.box(820, 410, 130, 60, ["어댑터 · 방언 B", "단건, 200 속 오류"], fill="#ffffff", stroke=LINE, size=12)
    s.box(680, 520, 130, 50, ["공급사 S1"], fill="#ffffff", stroke=LINE)
    s.box(820, 520, 130, 50, ["공급사 S2"], fill="#ffffff", stroke=LINE)
    for x in (745, 885):
        s.path([(x, 365), (x, 407)], "orange")
        s.path([(x, 470), (x, 517)], "orange")

    # 수집 엔진
    s.box(40, 450, 440, 100, [], fill=GRAY_BG)
    s.text(260, 478, "수집 엔진", 14, weight="bold")
    s.text(260, 502, "수요 신호 → 대상별 변경 빈도 추정 → 정책이 갱신 빈도를 정함", 12, INK2)
    s.text(260, 524, "마감이 이른 것부터, 같은 조합을 묶음으로 채워 미리 묻는다", 12, INK2)

    # 흐름: 탐색 → 저장소 (읽기만)
    s.path([(150, 146), (150, 259)], "blue", width=2.4)
    s.text(162, 196, "읽기만", 13, BLUE, anchor="start", weight="bold")
    s.text(162, 214, "리스트는 저장소만 읽는다", 12, BLUE, anchor="start")
    s.text(162, 230, "(요청 처리 중 공급사 호출 0)", 11.5, INK2, anchor="start")

    # 탐색 → 수요 신호 → 수집 엔진
    s.path([(340, 136), (362, 136), (362, 447)], "ink", dash=True)
    s.text(370, 420, "수요 신호", 12, INK2, anchor="start")

    # 상세 재조회, 리스트 대기 → 게이트웨이
    s.path([(340, 100), (620, 100), (620, 232), (677, 232)], "orange", dash=True)
    s.lines(398, 160, ["상세 재조회 (DETAIL)", "처음 보는 조합의 리스트 대기 (LIST_WAIT)", "몫 안에서만, 상한 시간까지만"],
            11.5, ORANGE, anchor="start", gap=16)

    # 결제 확인 → 게이트웨이
    s.path([(815, 146), (815, 212)], "orange")
    s.text(825, 172, "늘 공급사에 물음", 11.5, ORANGE, anchor="start")

    # 수집 엔진 → 게이트웨이
    s.path([(480, 500), (634, 500), (634, 350), (677, 350)], "orange")
    s.text(500, 492, "BACKGROUND (묶음 임대)", 11.5, ORANGE, anchor="start")

    # 게이트웨이 → Kafka → 저장소
    s.path([(680, 300), (608, 300)], "ink")
    s.text(644, 292, "관측", 11.5, INK2)
    s.path([(415, 300), (343, 300)], "ink")
    s.text(390, 292, "반영", 11.5, INK2)

    # 범례
    y = 640
    s.raw(f'<line x1="40" y1="{y}" x2="80" y2="{y}" stroke="{BLUE}" stroke-width="2.4"/>')
    s.text(88, y + 4, "저장소만 읽는 길", 12, anchor="start")
    s.raw(f'<line x1="230" y1="{y}" x2="270" y2="{y}" stroke="{ORANGE}" stroke-width="2"/>')
    s.text(278, y + 4, "공급사를 부르는 길 (모두 게이트웨이와 예산을 지남)", 12, anchor="start")
    s.raw(f'<line x1="630" y1="{y}" x2="670" y2="{y}" stroke="{INK2}" stroke-width="1.8" stroke-dasharray="6 4"/>')
    s.text(678, y + 4, "점선: 조건부 · 신호", 12, anchor="start")
    s.text(40, 668, "수치 없는 구조도다. 공급사 S1, S2와 방언 A, B는 가상이다.", 11, INK2, anchor="start")
    s.save("architecture.svg")


def request_flows():
    s = Svg(1020, 700, "화면별 요청 흐름: 리스트, 상세, 결제 확인")
    s.text(20, 34, "화면별 요청 흐름: 결제에 가까울수록 실시간에 가깝게", 18, anchor="start", weight="bold")
    s.text(20, 56, "파란색은 저장소만 쓰는 단계, 주황색은 공급사를 부르는 단계(게이트웨이와 예산을 지남)", 12, INK2, anchor="start")

    W = 310
    cols = [(20, "리스트", "공급사 호출 없음"), (355, "상세", "필요할 때만, 상한 안에서"), (690, "결제 확인", "늘 공급사")]
    for x, title, sub in cols:
        s.raw(f'<rect x="{x}" y="72" width="{W}" height="610" rx="10" fill="none" stroke="#dddddd"/>')
        s.text(x + W / 2, 96, title, 16, weight="bold")
        s.text(x + W / 2, 116, sub, 12, INK2)

    def common(x, req, first, cond, step, after, resp, notes):
        cx = x + W / 2
        s.box(x + 25, 130, W - 50, 40, [req], fill="#ffffff", stroke=LINE)
        s.path([(cx, 170), (cx, 189)])
        s.box(x + 25, 192, W - 50, 50, first, fill=BLUE_BG, stroke=BLUE)
        s.path([(cx, 242), (cx, 261)])
        s.diamond(cx, 312, 250, 96, cond)
        s.path([(cx, 360), (cx, 399)])
        s.text(cx + 8, 384, "예", 12, INK2, anchor="start")
        s.box(x + 25, 402, W - 50, 66, step, fill=ORANGE_BG, stroke=ORANGE)
        s.path([(cx, 468), (cx, 489)])
        s.box(x + 25, 492, W - 50, 44, after, fill=BLUE_BG, stroke=BLUE)
        s.path([(cx, 536), (cx, 577)])
        s.path([(cx + 125, 312), (x + W - 10, 312), (x + W - 10, 600), (x + W - 42, 600)])
        s.text(cx + 128, 304, "아니오", 12, INK2, anchor="start")
        s.box(x + 40, 580, W - 80, 40, [resp], fill="#ffffff", stroke=LINE)
        s.lines(cx, 648, notes, 11.5, INK2)

    common(20, "GET /api/properties", ["저장소에서 읽기", "예약 가능만, 20개씩"],
           ["첫 페이지가 비었고", "처음 보는 (지역, 조합)?"],
           ["리스트 대기", "LIST_WAIT 몫으로 상위 숙소를 물음", "별도 실행기, 최대 1초"],
           ["다시 읽어 응답"], "응답",
           ["요청 스레드는 공급사를 부르지 않는다", "몫이 바닥나면 기다리지 않는다"])
    common(355, "GET /api/properties/{id}", ["저장값 읽기", "공급사마다 따로 판단"],
           ["바뀌었을 확률 > 0.1", "또는 값 없음?"],
           ["재조회 (DETAIL)", "진행 중이면 합류", "같은 조합의 숙소를 끼워 실음"],
           ["반영을 상한 1초까지 기다림"], "저장소 값으로 응답",
           ["상한을 넘거나 몫이 없으면 저장값으로", "저장값도 없으면 그 공급사를 뺀다"])

    # 결제 확인
    x = 690
    cx = x + W / 2
    s.box(x + 25, 130, W - 50, 40, ["POST /api/checkout/quote"], fill="#ffffff", stroke=LINE)
    s.path([(cx, 170), (cx, 189)])
    s.box(x + 25, 192, W - 50, 50, ["공급사 가격 확인", "CHECKOUT 몫 (다른 칸도 가져감)"], fill=ORANGE_BG, stroke=ORANGE)
    s.path([(cx, 242), (cx, 261)])
    s.diamond(cx, 312, 170, 96, ["결과"])
    s.path([(cx - 85, 312), (x + 12, 312), (x + 12, 600), (x + 27, 600)])
    s.text(x + 16, 304, "MATCH", 11.5, INK2, anchor="start")
    lx, rx = x + 12, x + 162
    s.path([(cx, 360), (cx, 378), (lx + 70, 378), (lx + 70, 399)])
    s.text(lx + 76, 393, "CHANGED · SOLD_OUT", 10.5, INK2, anchor="start")
    s.box(lx + 20, 402, 125, 80, ["전체 재조회", "숙소·조합 전체", "refreshed에 실어", "화면을 한 번에 갱신"], fill=ORANGE_BG, stroke=ORANGE, size=12)
    s.path([(cx + 85, 312), (rx + 70, 312), (rx + 70, 399)])
    s.text(cx + 88, 304, "무응답", 11.5, INK2, anchor="start")
    s.box(rx + 5, 402, 130, 80, ["확인 못 함", "503 UNVERIFIED", "저장값으로", "결제하지 않음"], fill=ORANGE_BG, stroke=ORANGE, size=12)
    s.path([(lx + 82, 482), (lx + 82, 577)])
    s.path([(rx + 70, 482), (rx + 70, 577)])
    s.box(x + 25, 580, W - 50, 40, ["응답"], fill="#ffffff", stroke=LINE)
    s.lines(cx, 648, ["확인되지 않은 가격으로 결제하지 않는다", "실패 뒤 같은 화면의 두 번째 실패를 막는다"], 11.5, INK2)

    s.save("request-flows.svg")


def legacy_vs_this():
    s = Svg(1000, 560, "기존 구조와 이 구조의 공급사 호출 비교")
    s.text(30, 34, "기존 구조와 이 구조: 공급사 호출을 정하는 것이 다르다", 18, anchor="start", weight="bold")

    def panel(x, title, sub):
        s.raw(f'<rect x="{x}" y="56" width="460" height="480" rx="12" fill="#ffffff" stroke="{LINE}" stroke-width="1.2"/>')
        s.text(x + 230, 84, title, 16, weight="bold")
        s.text(x + 230, 104, sub, 12.5, INK2)

    # 왼쪽: 기존
    x0 = 30
    panel(x0, "기존 구조", "요청마다 공급사를 부르고 캐시와 제한기로 줄인다")
    s.box(x0 + 20, 125, 130, 50, ["사람 트래픽", "리스트·상세·결제"], fill="#ffffff", stroke=LINE, size=12)
    s.box(x0 + 175, 125, 120, 50, ["조회 서버", "캐시 · 제한기"], fill=GRAY_BG, stroke=LINE, size=12)
    s.box(x0 + 320, 125, 120, 50, ["공급사"], fill="#ffffff", stroke=LINE, size=12)
    for dy in (-12, 0, 12):
        s.path([(x0 + 150, 150 + dy), (x0 + 172, 150 + dy)], "orange", width=1.4)
        s.path([(x0 + 295, 150 + dy), (x0 + 317, 150 + dy)], "orange", width=1.4)
    s.text(x0 + 230, 228, "공급사 호출 = 조회 수 × 조회당 호출 수 × (1 − 캐시 적중률)", 12.5)

    # 오른쪽: 이 구조
    x1 = 510
    panel(x1, "이 구조", "미리 수집해 저장하고, 조회는 저장소에서 답한다")
    s.box(x1 + 20, 116, 130, 36, ["사람 트래픽"], fill="#ffffff", stroke=LINE, size=12)
    s.box(x1 + 165, 116, 130, 36, ["가격 저장소"], fill=BLUE_BG, stroke=BLUE, size=12)
    s.path([(x1 + 150, 134), (x1 + 162, 134)], "blue", width=1.6)
    s.text(x1 + 310, 139, "읽기만", 12, BLUE, anchor="start")
    s.box(x1 + 20, 170, 130, 36, ["수집 엔진"], fill=GRAY_BG, stroke=LINE, size=12)
    s.box(x1 + 165, 170, 130, 36, ["게이트웨이 · 예산"], fill=ORANGE_BG, stroke=ORANGE, size=12)
    s.box(x1 + 310, 170, 130, 36, ["공급사"], fill="#ffffff", stroke=LINE, size=12)
    s.path([(x1 + 150, 188), (x1 + 162, 188)], "orange", width=1.6)
    s.path([(x1 + 295, 188), (x1 + 307, 188)], "orange", width=1.6)
    s.path([(x1 + 230, 170), (x1 + 230, 155)], "ink", width=1.4)
    s.text(x1 + 238, 166, "관측", 11, INK2, anchor="start")
    s.text(x1 + 230, 228, "공급사 호출 ≤ 예산 (공급사 한도에서 정해 둠)", 12.5)

    # 개념 그래프
    def axes(x, curve, note, color):
        gx, gy, gw, gh = x + 60, 255, 360, 200
        s.raw(f'<line x1="{gx}" y1="{gy + gh}" x2="{gx + gw}" y2="{gy + gh}" stroke="{INK2}" stroke-width="1"/>')
        s.raw(f'<line x1="{gx}" y1="{gy}" x2="{gx}" y2="{gy + gh}" stroke="{INK2}" stroke-width="1"/>')
        s.text(gx + gw / 2, gy + gh + 28, "사람 트래픽 →", 12, INK2)
        s.raw(f'<text x="{gx - 18}" y="{gy + gh / 2}" font-size="12" fill="{INK2}" text-anchor="middle" '
              f'transform="rotate(-90 {gx - 18} {gy + gh / 2})">공급사 호출 →</text>')
        ly = gy + gh * 0.45
        s.raw(f'<line x1="{gx}" y1="{ly}" x2="{gx + gw}" y2="{ly}" stroke="{INK}" stroke-width="1.2" stroke-dasharray="5 4"/>')
        s.text(gx + gw - 4, ly - 8, "공급사 한도", 12, INK, anchor="end")
        pts = curve(gx, gy, gw, gh)
        s.raw(f'<polyline points="{" ".join(f"{a},{b}" for a, b in pts)}" fill="none" stroke="{color}" stroke-width="2.5"/>')
        s.lines(x + 230, gy + gh + 58, note, 12.5, INK)

    axes(x0, lambda gx, gy, gw, gh: [(gx, gy + gh - 4), (gx + gw, gy + 8)],
         ["호출이 트래픽에 비례한다. 대응은 기울기만 줄인다", "트래픽이 늘면 언젠가 한도를 넘는다"], ORANGE)
    axes(x1, lambda gx, gy, gw, gh: [(gx, gy + gh * 0.52), (gx + gw, gy + gh * 0.52)],
         ["호출이 예산으로 고정된다. 트래픽은 저장소가 받는다", "트래픽이 늘면 신선도 배분이 달라질 뿐이다"], BLUE)
    s.text(30, 552, "아래 두 그래프는 개념도다. 측정값은 b1-calls.svg에 있다.", 11, INK2, anchor="start")
    s.save("legacy-vs-this.svg")


if __name__ == "__main__":
    architecture()
    request_flows()
    legacy_vs_this()
