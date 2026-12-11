plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":v1"))
    testImplementation(kotlin("test"))
    testImplementation(project(":relay"))
}

application {
    mainClass.set("deciqueue.fake.FakeClientKt")
}

tasks.test { useJUnitPlatform() }
