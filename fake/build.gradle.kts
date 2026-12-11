plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":core"))
}

application {
    mainClass.set("deciqueue.fake.MainKt")
}
