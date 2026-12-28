package com.stryker.terminal.setup

import android.content.Context
import android.net.Uri
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

class BackupFileConnection(context: Context, uri: Uri) : LocalFileConnection(context, uri)

open class LocalFileConnection(context: Context, uri: Uri) : OfflineUriConnection(context, uri)

class NetworkConnection(private val sourceUrl: String) :
    SourceConnection {
  private var connection: HttpURLConnection? = null

  @Throws(IOException::class)
  override fun getInputStream(): InputStream {
    if (connection == null) {
      connection = openHttpConnection()
      connection!!.connectTimeout = 8000
      connection!!.readTimeout = 8000
    }
    return connection!!.inputStream
  }

  override fun getSize(): Int {
    return if (connection != null) {
      connection!!.contentLength
    } else 0

  }

  override fun close() {
    if (connection != null) {
      connection!!.disconnect()
    }
  }

  @Throws(IOException::class)
  private fun openHttpConnection(): HttpURLConnection {
    val arch = SetupHelper.determineArchName()

    // The bootstrap zip becomes the terminal rootfs; never fetch it
    // over cleartext or a non-HTTP scheme.
    val url = URL("$sourceUrl/boot/$arch.zip")
    if (!"https".equals(url.protocol, ignoreCase = true)) {
      throw IOException("Bootstrap source must use HTTPS: $sourceUrl")
    }
    return url.openConnection() as HttpURLConnection
  }
}

abstract class OfflineConnection : SourceConnection {
  private var inputStream: InputStream? = null

  @Throws(IOException::class)
  protected abstract fun openInputStream(): InputStream?

  @Throws(IOException::class)
  override fun getInputStream(): InputStream {
    if (inputStream == null) {
      inputStream = openInputStream()
    }
    return inputStream!!
  }

  override fun getSize(): Int {
    if (inputStream != null) {
      return try {
        inputStream!!.available()
      } catch (e: IOException) {
        e.printStackTrace()
        0
      }

    }
    return 0
  }

  override fun close() {
    if (inputStream != null) {
      try {
        inputStream!!.close()
      } catch (ignore: IOException) {
        ignore.printStackTrace()
      }

    }
  }
}

open class OfflineUriConnection(private val context: Context, private val uri: Uri) : OfflineConnection() {

  @Throws(IOException::class)
  override fun openInputStream(): InputStream? {
    return context.contentResolver.openInputStream(uri)
  }
}
