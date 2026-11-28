package io.github.pkdgood.metasearchlayer.app.catalog

import org.springframework.http.HttpStatus

/** 리스트 API의 오류 응답 `{ "error": 코드, "message": 설명 }`이 되는 예외(06 문서). */
class ListApiException(val status: HttpStatus, val code: String, message: String) : RuntimeException(message)
