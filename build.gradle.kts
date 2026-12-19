plugins {
    // Android Gradle Plugin 9.x includes built-in Kotlin support, so the
    // org.jetbrains.kotlin.android plugin must not be applied separately.
    id("com.android.application") version "9.5.3" apply false
    id("com.android.library") version "9.5.3" apply false
}
