dependencies {
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
}

// Use an integer for version numbers
version = 7

cloudstream {
    // All of these properties are optional, you can safely remove any of them.

    description = "Youtube Extension without ads and with support for 4k videos playback."
    authors = listOf("Deathscythe0x1")

    /**
    * Status int as one of the following:
    * 0: Down
    * 1: Ok
    * 2: Slow
    * 3: Beta-only
    **/
    status = 1 // Will be 3 if unspecified

    tvTypes = listOf("Movies","Anime","TV Series","Drama")

    requiresResources = true
    language = "en"

    // Random CC logo I found
    iconUrl = "https://www.google.com/s2/favicons?domain=youtube.com&sz=128"}

android {
    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
}
