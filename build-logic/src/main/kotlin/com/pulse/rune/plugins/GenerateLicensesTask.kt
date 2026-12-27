package com.pulse.rune.plugins

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

abstract class GenerateLicensesTask : DefaultTask() {

    // group:artifact:version of every third-party runtime dependency.
    @get:Input
    abstract val coordinates: ListProperty<String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    init {
        // POMs are resolved through project.dependencies at execution time.
        notCompatibleWithConfigurationCache("Resolves POM artifacts through the project's dependency handler")
    }

    private data class Licence(val name: String, val url: String)
    private data class Library(
        val coordinate: String, val name: String, val url: String, val licences: List<Licence>
    )

    @TaskAction
    fun generate() {
        val libraries = coordinates.get().map { coordinate ->
            val (group, artifact, version) = coordinate.split(":")
            val pom = readPom(group, artifact, version)
            val licences = pom?.let { findLicences(it, depth = 0) }.orEmpty()
            val name = pom?.childText("name")?.let { resolveProperties(it, group, artifact, version) }
                ?.takeIf { it.isNotBlank() } ?: "$group:$artifact"
            val url = pom?.childText("url").orEmpty()
            Library(coordinate, name, url, licences)
        }.sortedBy { it.name.lowercase() }

        val dir = outputDir.get().asFile.apply { mkdirs() }
        File(dir, "open_source_licenses.json").writeText(toJson(libraries))
        logger.lifecycle("Open source licences: ${libraries.size} libraries (${libraries.count { it.licences.isEmpty() }} without licence info)")
    }

    private fun readPom(group: String, artifact: String, version: String): Element? {
        val result = project.dependencies.createArtifactResolutionQuery()
            .forModule(group, artifact, version)
            .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
            .execute()
        val file = result.resolvedComponents
            .flatMap { it.getArtifacts(MavenPomArtifact::class.java) }
            .filterIsInstance<ResolvedArtifactResult>()
            .firstOrNull()?.file ?: return null
        return runCatching {
            DocumentBuilderFactory.newInstance().apply {
                // POMs are untrusted input - no external entities or DTDs.
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                isNamespaceAware = false
            }.newDocumentBuilder().parse(file).documentElement
        }.getOrNull()
    }

    // A POM without its own <licenses> inherits them from its <parent>.
    private fun findLicences(pom: Element, depth: Int): List<Licence> {
        val own = pom.child("licenses")?.children("license").orEmpty().map {
            Licence(it.childText("name").orEmpty().trim(), it.childText("url").orEmpty().trim())
        }.filter { it.name.isNotEmpty() || it.url.isNotEmpty() }
        if (own.isNotEmpty() || depth >= MAX_PARENT_DEPTH) return own
        val parent = pom.child("parent") ?: return emptyList()
        val g = parent.childText("groupId") ?: return emptyList()
        val a = parent.childText("artifactId") ?: return emptyList()
        val v = parent.childText("version") ?: return emptyList()
        return readPom(g, a, v)?.let { findLicences(it, depth + 1) }.orEmpty()
    }

    private fun resolveProperties(text: String, group: String, artifact: String, version: String) =
        text.replace("\${project.groupId}", group)
            .replace("\${project.artifactId}", artifact)
            .replace("\${project.version}", version)
            .replace("\${pom.artifactId}", artifact)
            .trim()

    private fun Element.child(tag: String): Element? = children(tag).firstOrNull()

    private fun Element.children(tag: String): List<Element> {
        val out = ArrayList<Element>()
        var n: Node? = firstChild
        while (n != null) {
            if (n is Element && n.tagName == tag) out += n
            n = n.nextSibling
        }
        return out
    }

    private fun Element.childText(tag: String): String? = child(tag)?.textContent?.trim()

    private fun toJson(libraries: List<Library>): String = buildString {
        append("[\n")
        libraries.forEachIndexed { i, lib ->
            append("  {\"name\":").append(lib.name.json())
            append(",\"artifact\":").append(lib.coordinate.json())
            append(",\"url\":").append(lib.url.json())
            append(",\"licenses\":[")
            append(lib.licences.joinToString(",") { "{\"name\":${it.name.json()},\"url\":${it.url.json()}}" })
            append("]}")
            if (i != libraries.lastIndex) append(",")
            append("\n")
        }
        append("]\n")
    }

    private fun String.json(): String = buildString {
        append('"')
        for (c in this@json) when {
            c == '"' -> append("\\\"")
            c == '\\' -> append("\\\\")
            c == '\n' -> append("\\n")
            c == '\r' -> append("\\r")
            c == '\t' -> append("\\t")
            c < ' ' -> append("\\u%04x".format(c.code))
            else -> append(c)
        }
        append('"')
    }

    private companion object {
        const val MAX_PARENT_DEPTH = 5
    }
}
