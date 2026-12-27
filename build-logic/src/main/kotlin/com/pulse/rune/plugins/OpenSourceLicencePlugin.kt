package com.pulse.rune.plugins

import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.kotlin.dsl.getByType
import java.util.Locale

// Apply to the application module. For every variant it registers a task that
// reads the POM of each third-party library on the runtime classpath and writes
// open_source_licenses.json into the variant's generated assets, which the app's
// "Open Source Licenses" screen renders. Re-runs automatically whenever the
// dependency set changes, so the list never goes stale.
class OpenSourceLicencePlugin : Plugin<Project> {
    override fun apply(project: Project) {
        project.pluginManager.withPlugin("com.android.application") {
            val components = project.extensions.getByType<ApplicationAndroidComponentsExtension>()
            components.onVariants { variant ->
                val capitalized = variant.name.replaceFirstChar { it.titlecase(Locale.ROOT) }
                val runtimeClasspath = project.configurations.named("${variant.name}RuntimeClasspath")

                val task = project.tasks.register(
                    "generate${capitalized}OpenSourceLicenses", GenerateLicensesTask::class.java
                ) {
                    description = "Collects licences of ${variant.name} runtime dependencies into an app asset."
                    coordinates.set(project.provider {
                        runtimeClasspath.get().incoming.resolutionResult.allComponents
                            .filter { it.isThirdParty() }
                            .mapNotNull { it.moduleVersion }
                            .map { "${it.group}:${it.name}:${it.version}" }
                            .distinct()
                            .sorted()
                    })
                }
                variant.sources.assets?.addGeneratedSourceDirectory(task, GenerateLicensesTask::outputDir)
            }
        }
    }

    private fun ResolvedComponentResult.isThirdParty(): Boolean = id !is ProjectComponentIdentifier
}
