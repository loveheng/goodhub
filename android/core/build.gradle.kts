// P1 内核抽纯（设计稿 native-migration.md §3 P1）：pure JVM 语义内核，
// 禁 Flutter/Android import（arch-guard-kotlin K1）、禁 Context 穿透；
// Flutter 平台通道留在 :app 桥。
plugins {
    // 版本随 settings.gradle.kts 根声明（2.4.0）；重复带版本会撞「already on the classpath」
    id("org.jetbrains.kotlin.jvm")
}

repositories {
    mavenCentral()
}

dependencies {
    testImplementation(kotlin("test"))
    // JSON 面：协议体构造（保插入序）+ golden 向量解析（单副本 = 仓根 test/golden/*.json）
    implementation("com.google.code.gson:gson:2.11.0")
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
