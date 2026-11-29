"""B1 스윕 결과 그래프 세 장을 SVG로 만든다. 값은 sweep.csv 그대로 쓴다.

사용: python3 make_charts.py <1단계 sweep.csv> <2단계 sweep.csv>
"""
import csv
import re
import sys
from pathlib import Path

import matplotlib

matplotlib.use("svg")
import matplotlib.pyplot as plt
from matplotlib.ticker import FixedLocator, FuncFormatter, NullLocator

OUT = Path(__file__).parent
INK, INK2, GRID = "#191919", "#666666", "#e4e4e4"
BLUE, ORANGE, GRAY = "#257de0", "#f47230", "#8a8a8a"

# 글자 폭 계산용 글꼴. 저장한 SVG에서는 sans-serif로 바꾼다.
plt.rcParams.update({
    "svg.fonttype": "none",
    "font.family": "Apple SD Gothic Neo",
    "font.size": 11,
    "axes.edgecolor": INK2, "axes.labelcolor": INK, "xtick.color": INK2, "ytick.color": INK2,
    "axes.spines.top": False, "axes.spines.right": False,
    "figure.facecolor": "#ffffff", "axes.facecolor": "#ffffff",
    "savefig.facecolor": "#ffffff",
})


def load(path):
    with open(path, newline="") as f:
        rows = list(csv.DictReader(f))
    return sorted(rows, key=lambda r: float(r["demandToBudgetActual"]))


def col(rows, key):
    return [float(r[key]) for r in rows]


def save(fig, name):
    path = OUT / name
    fig.savefig(path, format="svg", metadata={"Date": None})
    plt.close(fig)
    svg = path.read_text(encoding="utf-8")
    svg = re.sub(r"font-family:\s*'?Apple SD Gothic Neo'?", "font-family: sans-serif", svg)
    svg = re.sub(r"(font:[^;\"]*?)'?Apple SD Gothic Neo'?", r"\1sans-serif", svg)
    path.write_text(svg, encoding="utf-8")


def x_axis(ax, xs):
    ax.set_xscale("log")
    ax.xaxis.set_major_locator(FixedLocator([0.5, 1, 2, 5, 10]))
    ax.xaxis.set_minor_locator(NullLocator())
    ax.xaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:g}"))
    ax.set_xlabel("수요 ÷ 예산 (실측, 로그 축)")
    ax.grid(True, color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)


def calls(s1, s2):
    fig, ax = plt.subplots(figsize=(8.4, 5.4))
    for rows, marker, stage in ((s1, "o", "1단계(공급사 하나)"), (s2, "s", "2단계(공급사 둘)")):
        x = col(rows, "demandToBudgetActual")
        ax.plot(x, col(rows, "supplierCallsPerSec"), color=BLUE, marker=marker, ms=8, lw=2,
                mec="#ffffff", mew=1.5, label=f"이 구조의 공급사 호출 · {stage}")
        ax.plot(x, col(rows, "legacyCallsPerSec"), color=ORANGE, marker=marker, ms=8, lw=2, ls="--",
                mec="#ffffff", mew=1.5, label=f"계산선(기존 방식) · {stage}")
    for rows, ls in ((s1, ":"), (s2, "-.")):
        lim = float(rows[0]["supplierLimitPerSec"])
        ax.axhline(lim, color=INK, lw=1, ls=ls)
    ax.text(3.0, float(s1[0]["supplierLimitPerSec"]) * 0.93, f"1단계 한도 {float(s1[0]['supplierLimitPerSec']):g}/s",
            color=INK, fontsize=10, va="top", ha="right")
    ax.text(12.5, float(s2[0]["supplierLimitPerSec"]) * 1.06, f"2단계 한도 {float(s2[0]['supplierLimitPerSec']):g}/s (S1 + S2)",
            color=INK, fontsize=10, va="bottom", ha="right")
    # 양 끝 값만 직접 표시
    for rows in (s1, s2):
        r = rows[-1]
        x = float(r["demandToBudgetActual"])
        ax.annotate(f"{float(r['legacyCallsPerSec']):.1f}", (x, float(r["legacyCallsPerSec"])),
                    xytext=(8, -4), textcoords="offset points", fontsize=10, color=INK)
        ax.annotate(f"{float(r['supplierCallsPerSec']):.1f}", (x, float(r["supplierCallsPerSec"])),
                    xytext=(8, -4), textcoords="offset points", fontsize=10, color=INK)
    x_axis(ax, None)
    ax.set_yscale("log")
    ax.yaxis.set_major_locator(FixedLocator([2, 5, 10, 20, 50, 100, 200]))
    ax.yaxis.set_minor_locator(NullLocator())
    ax.yaxis.set_major_formatter(FuncFormatter(lambda v, _: f"{v:g}"))
    ax.set_ylim(3, 220)
    ax.set_xlim(0.38, 13)
    ax.set_ylabel("공급사 호출 (건/초, 로그 축)")
    ax.set_title("B1: 수요가 늘어도 공급사 호출은 한도 아래에서 평평하다", loc="left", fontsize=13, color=INK, pad=12)
    ax.legend(loc="upper left", fontsize=9.5, frameon=False, handlelength=3.5)
    fig.text(0.01, 0.01, "계산선 = 요청마다 공급사에 물었을 때의 호출 (1단계는 리스트·결제, 2단계는 상세·서버 간 조회 포함. 조회당 호출과 캐시 적중률은 설정값). "
             "x = 계산선 ÷ 한도.", fontsize=8.5, color=INK2)
    fig.tight_layout(rect=(0, 0.03, 1, 1))
    save(fig, "b1-calls.svg")


def targets_note(rows):
    pairs = ", ".join(f"{float(r['traffic.demandToBudget']):g} → {float(r['demandToBudgetActual']):.2f}" for r in rows)
    return f"설정한 수요 ÷ 예산 → 실측: {pairs}"


def quality(s2):
    fig, ax = plt.subplots(figsize=(8.4, 5.2))
    x = col(s2, "demandToBudgetActual")
    series = [
        ("listInclusionTop80", "상위 80% 포함률", BLUE, "o", "-"),
        ("realtimeMatchRate", "실시간 일치율", ORANGE, "s", "-"),
        ("theoreticalLimit.binaryOptimal", "이론 한계 (binary-optimal)", GRAY, "D", "--"),
    ]
    for key, label, color, marker, ls in series:
        y = col(s2, key)
        ax.plot(x, y, color=color, marker=marker, ms=8, lw=2, ls=ls, mec="#ffffff", mew=1.5, label=label)
        ax.annotate(f"{y[-1]:.3f}", (x[-1], y[-1]), xytext=(8, -4), textcoords="offset points", fontsize=10, color=INK)
        ax.annotate(f"{y[0]:.3f}", (x[0], y[0]), xytext=(-8, 6), textcoords="offset points", fontsize=10,
                    color=INK, ha="right")
    ax.axhline(0.95, color=INK, lw=1.2, ls=":")
    ax.text(10.5, 0.951, "Q1 기준 0.95", color=INK, fontsize=10, ha="right", va="bottom")
    x_axis(ax, x)
    ax.set_xlim(0.3, 12)
    ax.set_ylim(0.93, 1.005)
    ax.set_ylabel("비율 (0 ~ 1)")
    ax.set_title("B1 2단계: 리스트 품질", loc="left", fontsize=13, color=INK, pad=12)
    ax.legend(loc="lower left", fontsize=9.5, frameon=False)
    fig.text(0.01, 0.01, "2단계(공급사 둘) 작은 실험 3지점. " + targets_note(s2), fontsize=8.5, color=INK2)
    fig.tight_layout(rect=(0, 0.03, 1, 1))
    save(fig, "b1-quality.svg")


def selection(s2):
    fig, ax = plt.subplots(figsize=(8.4, 5.0))
    x = col(s2, "demandToBudgetActual")
    first = [v * 100 for v in col(s2, "firstSelectionFailureRate")]
    ideal = [v * 100 for v in col(s2, "idealFailureRate")]
    allow = [v + 2 for v in ideal]
    ax.fill_between(x, ideal, allow, color=BLUE, alpha=0.08, lw=0)
    ax.plot(x, allow, color=INK, lw=1.2, ls=":", label="허용선 (이상선 + 2%p, U1 기준)")
    ax.plot(x, first, color=BLUE, lw=3, marker="o", ms=10, mec="#ffffff", mew=1.5, label="첫 선택 실패율 (측정)")
    ax.plot(x, ideal, color=INK2, lw=1.5, ls="--", marker="D", ms=5, mfc="#ffffff", mec=INK2, mew=1.2, label="이상선 (상세 진입마다 실시간 값)")
    for xi, yi in zip(x, first):
        ax.annotate(f"{yi:.2f}%", (xi, yi), xytext=(0, 10), textcoords="offset points", fontsize=10, color=INK, ha="center")
    x_axis(ax, x)
    ax.set_xlim(0.3, 12)
    ax.set_ylim(-0.2, 3)
    ax.set_ylabel("객실 선택 중 가격 변동·매진 비율 (%)")
    ax.set_title("B1 2단계: 첫 선택 실패율은 이상선과 같다", loc="left", fontsize=13, color=INK, pad=12)
    ax.legend(loc="upper left", fontsize=9.5, frameon=False)
    fig.text(0.01, 0.01, "2단계(공급사 둘) 작은 실험 3지점. 측정점과 이상선이 겹친다. " + targets_note(s2), fontsize=8.5, color=INK2)
    fig.tight_layout(rect=(0, 0.03, 1, 1))
    save(fig, "b1-selection.svg")


if __name__ == "__main__":
    stage1, stage2 = load(sys.argv[1]), load(sys.argv[2])
    calls(stage1, stage2)
    quality(stage2)
    selection(stage2)
