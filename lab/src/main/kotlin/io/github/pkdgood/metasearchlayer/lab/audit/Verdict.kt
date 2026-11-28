package io.github.pkdgood.metasearchlayer.lab.audit

/** 판정 하나. `pass`가 null이면 표본이 모자라 판단하지 못한 것이다(08 문서 7절). */
data class Verdict(val pass: Boolean?, val detail: String)
