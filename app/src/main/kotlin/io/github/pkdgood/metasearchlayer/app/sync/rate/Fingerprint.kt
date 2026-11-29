package io.github.pkdgood.metasearchlayer.app.sync.rate

import io.github.pkdgood.metasearchlayer.core.event.PriceObservedEvent
import java.util.zip.CRC32C

/**
 * 이벤트의 값 지문(05 문서 8절). 옵션의 version, 이벤트의 version, requestedAtMs, eventId, source는 넣지 않는다.
 * CRC32C를 16진수 8자로 쓴다.
 */
internal object Fingerprint {
    fun of(event: PriceObservedEvent): String {
        val text = buildString {
            append(event.state)
            event.options.sortedBy { it.optionId }.forEach {
                append(';').append(it.optionId).append(',').append(it.roomTypeId).append(',')
                    .append(it.totalMinor).append(',').append(it.currency)
            }
        }
        val crc = CRC32C().apply { update(text.toByteArray(Charsets.UTF_8)) }
        return "%08x".format(crc.value)
    }
}
