package com.phms.app.manual

/**
 * Marks a manual check that must run only through `adb shell am instrument`. Gradle connected
 * runs skip it with the `notAnnotation` runner argument (app/build.gradle.kts).
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class ManualOnly
