// AGP 9+ has built-in Kotlin support, so there's deliberately no
// `org.jetbrains.kotlin.android` plugin applied anywhere in this project.
// If you're on an Android Studio release that predates AGP 9, see README.md
// for the two-line fallback.
plugins {
    id("com.android.application") version "9.3.1" apply false
}
