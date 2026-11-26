plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP 9 has built-in Kotlin; pin a newer KGP so it can read ML Kit's Kotlin 2.4 metadata.
    id("org.jetbrains.kotlin.android") version "2.4.10" apply false
}
