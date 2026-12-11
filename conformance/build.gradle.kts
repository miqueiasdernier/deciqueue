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
    // Run the suite against OpenPoet too: -Pdq.openpoet=http://127.0.0.1:8080
    listOf("dq.openpoet").forEach { k ->
        project.findProperty(k)?.let { systemProperty(k, it) }
    }
}
