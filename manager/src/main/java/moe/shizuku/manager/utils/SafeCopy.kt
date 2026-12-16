package moe.shizuku.manager.utils

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/** Hashes the stream in small chunks, so the size of the data does not matter. */
fun InputStream.sha256(): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(8192)
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/**
 * Writes [source] to a destination that may fail silently, such as a document provider, and reads
 * it back. Throws unless the destination then holds exactly the source.
 */
fun copyVerified(source: () -> InputStream, openOutput: () -> OutputStream?, openInput: () -> InputStream?) {
    (openOutput() ?: throw IOException("Could not open the file for writing")).use { output ->
        source().use { it.copyTo(output) }
    }
    val written = openInput()?.use { it.sha256() }
    if (written != source().use { it.sha256() }) throw IOException("The file was not written completely")
}

/** Replaces this file with [input] only if [accept] approves the new content, so a rejected file is never kept. */
fun File.replaceIfAccepted(input: InputStream, accept: (File) -> Boolean) {
    val candidate = File(path + ".tmp")
    try {
        candidate.outputStream().use { input.copyTo(it) }
        check(accept(candidate)) { "The file was rejected" }
        candidate.copyTo(this, overwrite = true)
    } finally {
        candidate.delete()
    }
}
