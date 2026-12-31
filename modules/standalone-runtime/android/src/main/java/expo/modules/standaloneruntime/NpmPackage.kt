package expo.modules.standaloneruntime

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** Reads a package as npm publishes it: what the registry says about it, its checksum, and the archive. No Android APIs. */
object NpmPackage {
  data class Release(val version: String, val url: String, val sha512: String)

  fun parse(json: String): Release {
    val root = JSONObject(json)
    val dist = root.getJSONObject("dist")
    val sum = dist.getString("integrity").split(' ').firstOrNull { it.startsWith("sha512-") } ?: throw IOException("the package has no checksum")
    val url = dist.getString("tarball")
    if (!url.startsWith("https://registry.npmjs.org/")) throw IOException("the package is in an unexpected place")
    return Release(root.getString("version"), url, sum.removePrefix("sha512-"))
  }

  /** The version of [name] that goes with this one: some packages keep their programs for each system apart. */
  fun variant(json: String, name: String): String {
    val wanted = JSONObject(json).optJSONObject("optionalDependencies")?.optString(name).orEmpty()
    val version = wanted.substringAfterLast('@')
    if (!version.matches(Regex("[0-9A-Za-z.-]+"))) throw IOException("there is no version for this phone")
    return version
  }

  fun sha512(file: File): String {
    val digest = MessageDigest.getInstance("SHA-512")
    file.inputStream().use { input ->
      val buffer = ByteArray(256 * 1024)
      while (true) {
        val n = input.read(buffer)
        if (n < 0) break
        digest.update(buffer, 0, n)
      }
    }
    return base64(digest.digest())
  }

  /** android.util.Base64 is missing in tests and java.util.Base64 on old phones. */
  fun base64(bytes: ByteArray): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    val out = StringBuilder()
    for (i in bytes.indices step 3) {
      val left = minOf(3, bytes.size - i)
      var bits = 0
      for (k in 0 until 3) bits = bits shl 8 or (if (k < left) bytes[i + k].toInt() and 0xff else 0)
      for (k in 0 until 4) out.append(if (k <= left) alphabet[bits shr (18 - 6 * k) and 63] else '=')
    }
    return out.toString()
  }

  /** Unpack the files, unchanged, into [into], each where [place] says. [progress] gets the bytes written and returns false to stop. */
  fun unpack(archive: InputStream, into: File, place: (String) -> String? = { it }, progress: (Long) -> Boolean): Boolean {
    var written = 0L
    GZIPInputStream(archive, 256 * 1024).use { input ->
      val header = ByteArray(512)
      val buffer = ByteArray(256 * 1024)
      while (true) {
        if (!fill(input, header)) return true
        if (header.all { it == 0.toByte() }) return true
        val name = text(header, 0, 100)
        val prefix = text(header, 345, 155)
        val size = text(header, 124, 12).trim().ifEmpty { "0" }.toLong(8)
        val type = header[156].toInt().toChar()
        val path = (if (prefix.isEmpty()) name else "$prefix/$name").substringAfter('/')
        val target = if ((type == '0' || type == '\u0000') && path.isNotEmpty()) place(path)?.let { File(into, it) } else null
        if (target != null && !target.canonicalPath.startsWith(into.canonicalPath + File.separator)) throw IOException("the package is damaged")
        target?.parentFile?.mkdirs()
        val out = target?.outputStream()
        try {
          var left = size
          while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (n < 0) throw IOException("the package is incomplete")
            out?.write(buffer, 0, n)
            left -= n
            written += n
            if (!progress(written)) return false
          }
        } finally {
          out?.close()
        }
        var padding = ((512 - size % 512) % 512).toInt()
        while (padding > 0) {
          val n = input.read(buffer, 0, padding)
          if (n < 0) throw IOException("the package is incomplete")
          padding -= n
        }
      }
    }
  }

  private fun fill(input: InputStream, into: ByteArray): Boolean {
    var have = 0
    while (have < into.size) {
      val n = input.read(into, have, into.size - have)
      if (n < 0) { if (have == 0) return false else throw IOException("the package is incomplete") }
      have += n
    }
    return true
  }

  private fun text(bytes: ByteArray, from: Int, length: Int): String {
    var end = from
    while (end < from + length && bytes[end] != 0.toByte()) end++
    return String(bytes, from, end - from, Charsets.UTF_8)
  }
}
