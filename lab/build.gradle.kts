plugins {
    application
}

application {
    mainClass = "io.github.pkdgood.metasearchlayer.lab.MainKt"
    applicationName = "lab"
}

dependencies {
    implementation(project(":core"))
    implementation(libs.jackson.module.kotlin)
    implementation(libs.jackson.dataformat.yaml)
    implementation(libs.kafka.clients)
}
