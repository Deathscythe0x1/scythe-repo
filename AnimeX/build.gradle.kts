version = 1

val sources = tasks.register<Sync>("prepareSite") {
    from(rootProject.file("anime-common")) { include("*.kt") }
    into(layout.buildDirectory.dir("generated/site"))
    filter { line: String -> line.replace("package com.scythe.shared", "package com.scythe.animex") }
}
android.sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/site"))
tasks.named("preBuild") { dependsOn(sources) }
configurations.getByName("testImplementation").extendsFrom(configurations.getByName("compileOnly"))
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testRuntimeOnly("dev.whyoleg.cryptography:cryptography-provider-jdk:0.6.0")
}

cloudstream {
    language = "en"
    description = "AnimeX • English anime • Browser playback tested. CloudStream playback unverified. Requires Android WebView."
    authors = listOf("Deathscythe0x1")
    status = 1
    tvTypes = listOf("Anime")
    iconUrl = "https://animex.one/favicon.ico"
}
