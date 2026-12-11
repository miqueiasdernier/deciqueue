plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
}

kotlin { jvmToolchain(17) }

dependencies {
    api(project(":core"))
    api(kotlin("test"))
    api("org.junit.jupiter:junit-jupiter:5.11.3")
    testImplementation(project(":fake"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // Point the suite at a real source: -Pdq.base=… -Pdq.fixture=… (see README).
    listOf("dq.base", "dq.fixture").forEach { k ->
        project.findProperty(k)?.let { systemProperty(k, it) }
    }
}
