package io.github.pkdgood.metasearchlayer.app.store

import io.github.pkdgood.metasearchlayer.core.model.Observation
import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.StayQuery
import io.github.pkdgood.metasearchlayer.core.model.SupplierId

/** `obs:{<pid>}:<sid>:<stayKey>` (05 문서 4절). 숙소 ID를 해시태그로 감싼다. */
internal object PriceKeys {
    fun of(propertyId: PropertyId, supplierId: SupplierId, stay: StayQuery): String =
        "obs:{${propertyId.value}}:${supplierId.value}:${stay.key}"

    fun of(observation: Observation): String = of(observation.propertyId, observation.supplierId, observation.stay)
}
