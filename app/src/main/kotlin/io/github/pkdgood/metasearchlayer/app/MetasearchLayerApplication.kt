package io.github.pkdgood.metasearchlayer.app

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.context.properties.ConfigurationPropertiesScan
import org.springframework.boot.runApplication

@SpringBootApplication
@ConfigurationPropertiesScan
class MetasearchLayerApplication

fun main(args: Array<String>) {
    runApplication<MetasearchLayerApplication>(*args)
}
