package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.core.model.Observation

/** 관측을 price-observed 토픽에 발행한다(05 문서 3절). */
interface ObservationPublisher {
    /** 모두 브로커에 기록되면 true. 하나라도 실패하면 false. 예외를 던지지 않는다. */
    fun publish(observations: List<Observation>): Boolean
}
