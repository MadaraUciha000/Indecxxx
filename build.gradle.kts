import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

plugins {
    id("com.android.application") version "8.2.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.22" apply false
}

val pluginInternalName = "Eporner"

tasks.register("make") {
    dependsOn(":app:assembleRelease")
    doLast {
        val apk = file("app/build/outputs/apk/release/app-release-unsigned.apk")
        if (!apk.exists()) error("Release APK missing at $apk")

        val outDir = file("build/cs").apply { mkdirs() }
        val outFile = File(outDir, "$pluginInternalName.cs")
        if (outFile.exists()) outFile.delete()

        ZipFile(apk).use { zip ->
            ZipOutputStream(outFile.outputStream()).use { zos ->
                zip.entries().asSequence()
                    .filter { it.name.endsWith(".dex") }
                    .forEach { entry ->
                        zos.putNextEntry(ZipEntry(entry.name))
                        zip.getInputStream(entry).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(file("manifest.json").readBytes())
                zos.closeEntry()
            }
        }
        println("Plugin built -> ${outFile.absolutePath}")
    }
}