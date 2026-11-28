package io.github.pkdgood.metasearchlayer.app.projector

import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

/** 토픽 값의 JSON 변환. 모르는 필드는 무시하고 읽는다(05 문서 2절). */
object EventJson {
    private val mapper: JsonMapper = JsonMapper.builder()
        .addModule(KotlinModule.Builder().build())
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .build()

    fun write(event: PriceObservedEvent): String = mapper.writeValueAsString(event)

    /** 형식이 틀리면 JacksonException. */
    fun read(json: String): PriceObservedEvent = mapper.readValue(json, PriceObservedEvent::class.java)
}
