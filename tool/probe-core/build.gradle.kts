// P0 抽纯可行性探针（设计稿 native-migration.md §3 P0｜10）：独立 Gradle 项目，
// 零 Flutter/Android 纠缠——证明 AgentLoop 语义链可以 pure JVM Kotlin 承载并
// 由向量驱动测试。真实 P1 的 :core:* 模块接入 goodhub android 构建链是 P1 施工项。
plugins {
    kotlin("jvm") version "2.1.20"
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
