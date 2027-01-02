version = 12

// Exercise the provider against the same CloudStream API used to compile the plugin.
configurations.getByName("testImplementation").extendsFrom(configurations.getByName("compileOnly"))

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testRuntimeOnly("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
    // CloudStream initializes its extractor registry when constructing playback links.
    testRuntimeOnly("dev.whyoleg.cryptography:cryptography-provider-jdk:0.6.0")
}

cloudstream {
    language = "hi"
    description = "KatWorld All-in-One (PikaHD, KatmovieHD, MoviesBaba, KatDrama, Katmovie4K, Katmovie18 [NSFW])"
    authors = listOf("Deathscythe0x1")

    status = 1
    tvTypes = listOf(
        "Anime",
        "AnimeMovie",
        "TvSeries",
        "Movie",
        "AsianDrama"
    )

    iconUrl = "https://www.google.com/s2/favicons?domain=katworld.net&sz=%size%"
}
