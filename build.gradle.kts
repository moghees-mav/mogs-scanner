import dev.detekt.gradle.extensions.DetektExtension

// Top-level build file. Versions are pinned in gradle/libs.versions.toml (AGENT_RULES 7).
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.detekt) apply false
}

// Static analysis runs in every module, including modules that do not have sources yet.
// Detekt is applied by id (the version comes from the catalog entry declared above) so that no
// module build file has to repeat the plugin block, and so that `check` fails on a violation
// anywhere in the build rather than only in :app.
subprojects {
    apply(plugin = "dev.detekt")

    extensions.configure<DetektExtension> {
        buildUponDefaultConfig.set(true)
        parallel.set(true)
        config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
    }
}
