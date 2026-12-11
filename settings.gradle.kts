pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "deciqueue"

include(":core", ":fake", ":conformance", ":v1", ":relay")

// The Android module needs an SDK. Without one (a JVM-only machine) the
// protocol, the fake source and the conformance suite still build and test.
val hasSdk = System.getenv("ANDROID_HOME") != null ||
    System.getenv("ANDROID_SDK_ROOT") != null ||
    file("local.properties").exists()
if (hasSdk) include(":app")
