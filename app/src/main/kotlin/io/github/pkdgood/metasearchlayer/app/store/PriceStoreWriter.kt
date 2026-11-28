package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.Observation

/** 가격 저장소에 쓴다. app.store(선언과 구현) 밖에서는 app.projector만 참조할 수 있다(구조 규칙 R4). */
interface PriceStoreWriter {
    /** store_put의 반환값. 반영했으면 true, 버전이 같거나 낮아 건너뛰었으면 false */
    fun put(observation: Observation): Boolean
}
