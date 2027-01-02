version = 2

// Bundle the existing range reader and HubCloud parser in this independent CS3.
// Give them a private package so the installed plugins can be updated separately.
val playbackSources = tasks.register<Sync>("preparePlaybackSources") {
    from(rootProject.file("KatWorld/src/main/kotlin/com/katworld")) {
        include("PikaArchive.kt", "PikaStream.kt")
    }
    from(rootProject.file("FourKHDHub/src/main/kotlin/com/fourkhdhub")) {
        include("Playback.kt", "HubRedirect.kt")
    }
    into(layout.buildDirectory.dir("generated/animeVilla"))
    filter { line: String ->
        when (line) {
            "package com.katworld", "package com.fourkhdhub" -> "package com.animevilla"
            else -> line
        }
    }
}
android.sourceSets.getByName("main").java.srcDir(layout.buildDirectory.dir("generated/animeVilla"))
tasks.named("preBuild") { dependsOn(playbackSources) }
configurations.getByName("testImplementation").extendsFrom(configurations.getByName("compileOnly"))

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    testRuntimeOnly("dev.whyoleg.cryptography:cryptography-provider-jdk:0.6.0")
}

cloudstream {
    language = "hi"
    description = "AnimeVilla Hindi dubbed anime series, movies, trending and ongoing releases"
    authors = listOf("Deathscythe0x1")
    status = 1
    tvTypes = listOf("Anime", "AnimeMovie")
    iconUrl = "https://animevilla.net/disk/cropped-fevicon.png"
}
