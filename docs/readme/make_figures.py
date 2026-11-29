"""README 그림(기존 구조, 구조, 핵심 결과, 정책 비교)을 같은 스타일의 SVG로 만든다.

사용: python3 docs/readme/make_figures.py
값은 docs/results/stage-2-runlog.md의 B1, A1 결과와 docs/report.md의 수치를 그대로 쓴다.
"""
from pathlib import Path

OUT = Path(__file__).parent
FONT = "-apple-system, BlinkMacSystemFont, 'Pretendard', 'Apple SD Gothic Neo', 'Noto Sans KR', 'Segoe UI', sans-serif"
INK, MUTED, LINE, SOFT = "#1a1a1a", "#6b6b6b", "#d9d9d9", "#f6f6f4"
READ, CALL = "#2f74b5", "#b4532a"  # 저장소만 읽는 길, 공급사를 부르는 길 (색각 검사 통과)


def svg(w, h, body, label):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" '
            f'role="img" aria-label="{label}" font-family="{FONT}">\n'
            '<defs>'
            + "".join(f'<marker id="a-{n}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">'
                      f'<path d="M0,0 L10,5 L0,10 z" fill="{c}"/></marker>' for n, c in (("read", READ), ("call", CALL), ("muted", MUTED)))
            + f'</defs>\n<rect width="{w}" height="{h}" fill="#ffffff"/>\n{body}</svg>\n')


def text(x, y, s, size=14, color=INK, weight=400, anchor="start"):
    return f'<text x="{x}" y="{y}" font-size="{size}" fill="{color}" font-weight="{weight}" text-anchor="{anchor}">{s}</text>\n'


def box(x, y, w, h, title, sub=None, fill="#ffffff", stroke=LINE):
    s = f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="6" fill="{fill}" stroke="{stroke}" stroke-width="1.2"/>\n'
    cy = y + h / 2 + (-4 if sub else 5)
    s += text(x + w / 2, cy, title, 14, INK, 600, "middle")
    if sub:
        s += text(x + w / 2, cy + 19, sub, 12, MUTED, 400, "middle")
    return s


def arrow(d, kind, dashed=False):
    color = {"read": READ, "call": CALL, "muted": MUTED}[kind]
    dash = ' stroke-dasharray="5 4"' if dashed else ""
    return f'<path d="{d}" fill="none" stroke="{color}" stroke-width="2"{dash} marker-end="url(#a-{kind})"/>\n'


def legacy():
    """기존 구조의 데이터 흐름. 사용자 조회가 캐시 미스면 그 자리에서 공급사를 호출한다."""
    b = ""
    b += text(30, 34, "기존 구조: 캐시 미스면 조회 경로에서 공급사를 호출", 15, INK, 700)
    # 사용자 요청
    b += box(30, 70, 170, 56, "리스트 조회", "페이지의 숙소마다 가용성 조회")
    b += box(30, 180, 170, 56, "상세 · 결제", "캐시를 읽지 않음(실시간)")
    # 캐시 조회와 응답
    b += box(250, 70, 180, 56, "캐시 조회", "cache-aside", fill="#eef4fb", stroke=READ)
    b += box(500, 64, 110, 44, "응답")
    b += arrow("M200,98 H246", "read") + arrow("M430,86 H496", "read")
    b += text(442, 80, "hit", 11.5, READ, 600)
    # 미스 경로
    b += box(250, 180, 180, 56, "요청 합치기", "같은 키 동시 요청은 1회")
    b += box(560, 180, 170, 56, "공급사 API", "실시간 호출", fill="#fbf1ec", stroke=CALL)
    b += arrow("M340,126 V176", "call") + text(348, 156, "miss", 11.5, CALL, 600)
    b += arrow("M200,208 H246", "call") + arrow("M430,208 H556", "call")
    # 받은 값이 저장되는 곳
    b += box(360, 300, 300, 62, "Redis 캐시 저장", "TTL 30분 ~ 12시간 · 품절 5분 · 실패 2분")
    b += box(680, 300, 160, 62, "DB 되쓰기", "체크인까지 보관 · 참고용")
    b += box(856, 300, 134, 62, "가격 풀(Redis)", "정렬 · 필터용")
    for x in (510, 760, 923):
        b += arrow(f"M645,236 V268 H{x} V296", "muted")
    b += arrow("M470,300 V116 H434", "muted", True)
    b += text(478, 160, "다음 조회의 hit", 11, MUTED)
    # 결론
    b += text(30, 410, "공급사 호출 ≈ 리스트 조회 × 페이지당 숙소 수 × 캐시 미스율 + 상세 · 결제 조회", 13.5, CALL, 600)
    b += text(30, 432, "사용자가 늘면 공급사 호출도 함께 늘어납니다", 13.5, CALL, 600)
    y = 462
    b += f'<line x1="30" y1="{y}" x2="58" y2="{y}" stroke="{READ}" stroke-width="2"/>' + text(66, y + 4, "캐시 읽기", 12, INK)
    b += f'<line x1="170" y1="{y}" x2="198" y2="{y}" stroke="{CALL}" stroke-width="2"/>' + text(206, y + 4, "공급사 호출 경로", 12, INK)
    b += f'<line x1="350" y1="{y}" x2="378" y2="{y}" stroke="{MUTED}" stroke-width="2"/>' + text(386, y + 4, "받은 값 저장", 12, INK)
    return svg(1000, 480, b, "기존 구조의 데이터 흐름: 캐시 미스면 조회 경로에서 공급사를 호출")


def architecture():
    b = ""
    b += text(40, 40, "사용자 화면", 13, MUTED, 600)
    screens = [(56, "리스트", "저장값, 빈 첫 페이지만 대기"), (122, "서버 간 조회", "저장값만 읽음"),
               (206, "상세", "달라졌을 확률 높을 때만 물음"), (272, "결제 확인", "항상 공급사에 확인")]
    for y, t, s in screens:
        b += box(40, y, 210, 50, t, s)
    b += box(360, 76, 230, 70, "가격 저장소", "Redis · 모든 화면이 같은 값", fill="#eef4fb", stroke=READ)
    b += box(360, 372, 230, 70, "수집 엔진", "수요 × 변경 빈도로 갱신 순서")
    b += box(700, 30, 250, 56, "공급사 S1 · S2", "분당 호출 한도")
    # 게이트웨이
    b += f'<rect x="700" y="160" width="250" height="180" rx="6" fill="#fbf1ec" stroke="{CALL}" stroke-width="1.2"/>\n'
    b += text(825, 188, "게이트웨이", 14, INK, 600, "middle") + text(825, 207, "공급사별 호출 한도 · Redis Lua로 원자적 배분", 11.5, MUTED, 400, "middle")
    for i, chip in enumerate(["① 결제 확인", "② 상세", "③ 리스트 대기", "④ 수집"]):
        cx, cy = 716 + (i % 2) * 113, 222 + (i // 2) * 40
        b += f'<rect x="{cx}" y="{cy}" width="105" height="30" rx="4" fill="#ffffff" stroke="{LINE}"/>\n'
        b += text(cx + 52.5, cy + 20, chip, 12, INK, 500, "middle")
    b += text(825, 325, "번호 순으로 몫을 보호", 11.5, MUTED, 400, "middle")
    # 선
    b += arrow("M250,81 H300 V104 H356", "read") + arrow("M250,147 H300 V124 H356", "read")
    b += arrow("M250,231 H696", "call", True) + arrow("M250,297 H696", "call")
    b += arrow("M250,95 H320 V184 H696", "call", True)
    b += text(400, 178, "빈 첫 페이지만 (리스트 대기)", 11, CALL)
    b += arrow("M590,407 H825 V344", "call")
    b += arrow("M825,160 V90", "call")
    b += arrow("M728,160 V118 H594", "muted", True)
    b += text(718, 138, "관측값 저장", 11, MUTED, 400, "end") + text(718, 152, "(버전 비교)", 11, MUTED, 400, "end")
    b += arrow("M145,322 V407 H356", "muted", True)
    b += text(156, 398, "수요 신호", 11, MUTED)
    b += text(610, 400, "한도 안에서 미리", 11.5, CALL)
    # 범례
    y = 480
    b += f'<line x1="40" y1="{y}" x2="72" y2="{y}" stroke="{READ}" stroke-width="2"/>' + text(80, y + 4, "저장소만 읽는 길 (공급사 호출 없음)", 12, INK)
    b += f'<line x1="340" y1="{y}" x2="372" y2="{y}" stroke="{CALL}" stroke-width="2"/>' + text(380, y + 4, "공급사를 부르는 길 (모두 게이트웨이를 거침)", 12, INK)
    b += f'<line x1="680" y1="{y}" x2="712" y2="{y}" stroke="{MUTED}" stroke-width="2" stroke-dasharray="5 4"/>' + text(720, y + 4, "점선: 조건부 · 신호", 12, INK)
    return svg(990, 500, b, "구조: 조회는 저장소, 공급사 호출은 게이트웨이 한 곳")


def calls_chart():
    xs, ours, legacy, limit = [0.44, 1.76, 7.17], [12.9, 13.5, 14.4], [8.9, 35.2, 143.5], 20
    L, R, T, B = 80, 860, 40, 340  # 그림 영역
    sx = lambda x: L + (x / 8) * (R - L)
    sy = lambda v: B - (v / 160) * (B - T)
    b = ""
    for v in range(0, 161, 40):
        b += f'<line x1="{L}" y1="{sy(v)}" x2="{R}" y2="{sy(v)}" stroke="#ececec"/>' + text(L - 10, sy(v) + 4, v, 12, MUTED, 400, "end")
    for x in range(0, 9, 2):
        b += text(sx(x), B + 22, x, 12, MUTED, 400, "middle")
    b += f'<line x1="{L}" y1="{B}" x2="{R}" y2="{B}" stroke="#bdbdbd"/>\n'
    b += text((L + R) / 2, B + 48, "사용자 수요 ÷ 공급사 호출 한도", 13, INK, 500, "middle")
    b += f'<text x="24" y="{(T + B) / 2}" font-size="13" fill="{INK}" font-weight="500" text-anchor="middle" transform="rotate(-90 24 {(T + B) / 2})">공급사 호출 (건/초)</text>\n'
    b += f'<line x1="{L}" y1="{sy(limit)}" x2="{R}" y2="{sy(limit)}" stroke="{INK}" stroke-width="1.2" stroke-dasharray="6 4"/>'
    b += text(R, sy(limit) - 8, "공급사 한도 20/s", 12, INK, 500, "end")
    for data, color, name in ((legacy, CALL, "기존 구조였다면"), (ours, READ, "이 구조(측정)")):
        pts = " ".join(f"{sx(x)},{sy(v)}" for x, v in zip(xs, data))
        b += f'<polyline points="{pts}" fill="none" stroke="{color}" stroke-width="2.5" stroke-linejoin="round"/>\n'
        for x, v in zip(xs, data):
            b += f'<circle cx="{sx(x)}" cy="{sy(v)}" r="5" fill="{color}" stroke="#ffffff" stroke-width="2"/>\n'
    b += text(sx(7.17) + 12, sy(143.5) + 4, "143.5", 13, INK, 600)
    b += text(sx(7.17) + 12, sy(14.4) + 18, "14.4", 13, INK, 600)
    # 범례
    b += f'<line x1="{L + 16}" y1="{T + 8}" x2="{L + 44}" y2="{T + 8}" stroke="{CALL}" stroke-width="2.5"/>' + text(L + 52, T + 12, "기존 구조였다면 (조회마다 공급사 호출, 계산값)", 12.5, INK)
    b += f'<line x1="{L + 16}" y1="{T + 30}" x2="{L + 44}" y2="{T + 30}" stroke="{READ}" stroke-width="2.5"/>' + text(L + 52, T + 34, "이 구조 (측정값)", 12.5, INK)
    return svg(900, 400, b, "사용자 수요가 늘어도 이 구조의 공급사 호출은 한도 아래에서 평평하다")



def policies_chart():
    rows = [("균등", 78.0), ("변경 빈도 비례", 89.0), ("수요만", 99.0), ("binary-optimal", 100.0), ("harmonic-optimal (기본값)", 99.5)]
    L, R, T = 230, 820, 56
    b = text(40, 30, "같은 한도에서 계산된 신선도 (이론상 최적 = 100%)", 13, MUTED, 600)
    for i, (name, v) in enumerate(rows):
        y = T + i * 46
        color = READ if "기본값" in name else "#c4c8cc"
        w = (v / 100) * (R - L)
        b += text(L - 14, y + 19, name, 13.5, INK, 600 if "기본값" in name else 400, "end")
        b += f'<rect x="{L}" y="{y}" width="{w}" height="28" rx="3" fill="{color}"/>\n'
        b += text(L + w + 10, y + 19, f"{v:g}%", 13, INK, 600)
    b += text(40, T + 5 * 46 + 26, "최적 정책은 균등 대비 +27 ~ 28%. binary-optimal은 너무 자주 바뀌는 숙소를 포기해, 첫 페이지가 빈 경우가 더 많았습니다(harmonic 9건 대 17 ~ 26건).", 12, MUTED)
    return svg(900, T + 5 * 46 + 44, b, "수집 정책별 신선도 비교")


for name, fn in (("legacy-flow.svg", legacy), ("architecture.svg", architecture),
                 ("calls.svg", calls_chart), ("policies.svg", policies_chart)):
    (OUT / name).write_text(fn(), encoding="utf-8")
    print("wrote", OUT / name)
