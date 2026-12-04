package app.amphora.buildlogic

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.variant.AndroidComponentsExtension
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult
import org.gradle.api.DefaultTask
import org.gradle.api.JavaVersion
import org.gradle.api.Project
import org.gradle.api.artifacts.VersionCatalog
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.w3c.dom.Element

internal const val SDK_COMPILE = 37

// Wine runs from the app's files dir. Apps targeting API 29+ may not execve()
// files there (W^X); the SDK starts the loader and wineserver through
// /system/bin/linker64, and Wine does the same for its own children.
internal const val SDK_TARGET = 36

// Android 12 (API 31): first OS with Adreno 7xx (D4), Build.SOC_MODEL,
// VibratorManager, and ASurfaceControl_acquire / setEnableBackPressure.
internal const val SDK_MIN = 31

internal val Project.libs: VersionCatalog
    get() = extensions.getByType<VersionCatalogsExtension>().named("libs")

/**
 * Shared Android settings. With AGP 9's built-in Kotlin, the Kotlin JVM target
 * follows compileOptions.targetCompatibility.
 */
internal fun CommonExtension.configureCommonAndroid() {
    compileSdk = SDK_COMPILE
    compileOptions.sourceCompatibility = JavaVersion.VERSION_17
    compileOptions.targetCompatibility = JavaVersion.VERSION_17
    testOptions.unitTests.isReturnDefaultValues = true
    lint.apply {
        // A warning nobody has to act on is a warning everybody learns to skip.
        warningsAsErrors = true
        abortOnError = true
        ignoreTestSources = true
        // "A newer version exists" is upstream news, not a defect in this tree.
        disable += setOf("NewerVersionAvailable", "GradleDependency", "AndroidGradlePluginVersion")
    }
}

internal fun Project.addCommonDependencies() {
    val catalog = libs
    dependencies.apply {
        add("implementation", catalog.findLibrary("kotlinx-coroutines-android").get())
        add("testImplementation", catalog.findLibrary("junit4").get())
        add("testImplementation", catalog.findLibrary("kotlinx-coroutines-test").get())
    }
}

/**
 * Generates `values-en/strings.xml` from the default English `values/strings.xml`
 * (omitting `translatable="false"` entries). Without an explicit `(en)` resource
 * qualifier, Android 7.0+ `ResTable` scans past `en` in a multi-locale list
 * (such as `[en, zh-Hans-CN]` from `LocaleManager` on Chinese devices) and picks
 * `values-zh-rCN` before falling back to unqualified `values/`.
 */
@CacheableTask
abstract class GenerateEnglishStringsTask : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val sourceFile: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(sourceFile.get().asFile)
        val root = doc.documentElement
        val toRemove = mutableListOf<org.w3c.dom.Node>()
        val children = root.childNodes
        for (i in 0 until children.length) {
            val node = children.item(i)
            if (node is Element && node.getAttribute("translatable") == "false") {
                toRemove += node
            }
        }
        toRemove.forEach { root.removeChild(it) }

        val outFile = outputDir.get().file("values-en/strings.xml").asFile
        outFile.parentFile.mkdirs()
        TransformerFactory.newInstance().newTransformer().apply {
            setOutputProperty(OutputKeys.ENCODING, "UTF-8")
            setOutputProperty(OutputKeys.INDENT, "no")
            transform(DOMSource(doc), StreamResult(outFile))
        }
    }
}

internal fun Project.registerEnglishStringsGeneration() {
    val stringsFile = layout.projectDirectory.file("src/main/res/values/strings.xml")
    if (!stringsFile.asFile.isFile) return
    val androidComponents = extensions.getByType(AndroidComponentsExtension::class.java)
    androidComponents.onVariants { variant ->
        val capName = variant.name.replaceFirstChar { it.uppercaseChar() }
        val task =
            tasks.register<GenerateEnglishStringsTask>("generate${capName}EnglishStrings") {
                sourceFile.set(stringsFile)
            }
        variant.sources.res?.addGeneratedSourceDirectory(task, GenerateEnglishStringsTask::outputDir)
    }
}
