package com.taikoris.rhythmos

import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import org.json.JSONObject

internal const val PROJECT_URL = "https://github.com/sakibulhasannirob/Rhythmos"
internal const val RELEASES_URL = "$PROJECT_URL/releases"

internal data class AppRelease(
    val tag: String,
    val size: Long,
    val sha256: String,
    val notes: String,
    val releaseBase: String,
) {
    val releaseUrl get() = "$releaseBase/tag/$tag"
    val downloadUrl get() = "$releaseBase/download/$tag/Rhythmos.apk"
    fun toJson() = JSONObject().put("tag", tag).put("size", size).put("sha256", sha256)
        .put("notes", notes).put("releaseBase", releaseBase)

    companion object {
        private val versionPattern = Regex("v?([0-9]+)\\.([0-9]+)\\.([0-9]+)")
        private val digestPattern = Regex("[0-9a-f]{64}")
        private val releaseBasePattern = Regex("https://github\\.com/[A-Za-z0-9-]+/[A-Za-z0-9_.-]+/releases")

        fun parseLatest(json: JSONObject, installed: String): AppRelease? {
            val tag = json.getString("tag_name")
            if (json.optBoolean("draft") || json.optBoolean("prerelease") || !isNewer(tag, installed)) return null
            val apk = json.optJSONArray("assets").objects().firstOrNull {
                it.optString("name") == "Rhythmos.apk" && it.optString("state") == "uploaded"
            } ?: throw IOException("The release is missing Rhythmos.apk.")
            val releaseBase = baseBefore(json.optString("html_url"), "/tag/$tag")
                ?: throw IOException("GitHub did not provide a valid release link.")
            return validated(tag, apk.optLong("size"), apk.optString("digest").removePrefix("sha256:"),
                json.optString("body").take(6_000), releaseBase)
        }

        fun fromCache(json: JSONObject, installed: String): AppRelease? {
            val tag = json.getString("tag")
            if (!isNewer(tag, installed)) return null
            return validated(tag, json.getLong("size"), json.getString("sha256"), json.getString("notes"),
                json.optString("releaseBase", RELEASES_URL))
        }

        fun version(text: String): List<Int>? {
            val match = versionPattern.matchEntire(text) ?: return null
            return match.groupValues.drop(1).map { it.toIntOrNull() ?: return null }
        }

        fun isNewer(tag: String, installed: String): Boolean {
            val candidate = version(tag) ?: return false
            val current = version(installed) ?: return false
            return (candidate.zip(current).firstOrNull { it.first != it.second }
                ?.let { it.first > it.second }) ?: false
        }

        fun baseBefore(url: String, suffix: String): String? =
            url.takeIf { it.endsWith(suffix) }?.removeSuffix(suffix)?.takeIf(releaseBasePattern::matches)

        fun fromPublishedArtifact(tag: String, size: Long, digest: String, releaseBase: String): AppRelease =
            validated(tag, size, digest, "", releaseBase)

        private fun validated(tag: String, size: Long, digest: String, notes: String, releaseBase: String): AppRelease {
            if (size <= 0 || !digestPattern.matches(digest)) throw IOException("The APK lacks a valid checksum or size.")
            if (!releaseBasePattern.matches(releaseBase)) throw IOException("The release link is invalid.")
            return AppRelease(tag, size, digest, notes, releaseBase)
        }
    }
}

internal class InvalidAppUpdate(message: String) : IOException(message)

@Suppress("DEPRECATION")
internal class UpdateApkVerifier(private val packages: PackageManager, private val packageName: String) {
    private val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    private val installed get() = packages.getPackageInfo(packageName, flags)
    val versionName get() = installed.versionName.orEmpty()

    fun verifyPackage(file: File, release: AppRelease) {
        val candidate = packages.getPackageArchiveInfo(file.path, flags)
            ?: throw InvalidAppUpdate("Android could not read the update APK.")
        val current = installed
        val signers = current.signers()
        if (candidate.packageName != packageName || candidate.code() <= current.code() ||
            AppRelease.version(candidate.versionName.orEmpty()) != AppRelease.version(release.tag) ||
            signers.isEmpty() || candidate.signers() != signers
        ) throw InvalidAppUpdate("The APK's app ID, version or signing certificate does not match this update.")
    }

    private fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

    private fun PackageInfo.signers(): Set<String> {
        val certificates = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        return certificates.orEmpty().map { it.toByteArray().sha256() }.toSet()
    }
}

internal fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).hex()
internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }
