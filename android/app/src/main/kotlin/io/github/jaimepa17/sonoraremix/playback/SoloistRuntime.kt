package io.github.jaimepa17.sonoraremix.playback

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.system.Os
import android.util.Log
import java.io.File
import java.net.Inet4Address

/**
 * Prepares the Android glibc/memfd/PulseAudio-FIFO environment for Spotify Soloist (`arm64-v8a`).
 */
object SoloistRuntime {
    private const val TAG = "SoloistRuntime"

    data class Paths(
        val nativeLibDir: String,
        val libDir: String,
        val caPem: String,
        val workDir: String,
        val tmpDir: String,
        val pcmFifo: String,
    )

    @Volatile
    private var networkCallbackRegistered = false

    private val LINKS = linkedMapOf(
        "ld-linux-aarch64.so.1" to "libsqld.so",
        "libc.so.6" to "libsqc.so",
        "libm.so.6" to "libsqm.so",
        "libpthread.so.0" to "libsqpthread.so",
        "libdl.so.2" to "libsqdl.so",
        "librt.so.1" to "libsqrt.so",
        "libgcc_s.so.1" to "libsqgcc.so",
        "libatomic.so.1" to "libsqatomic.so",
        "libpulse.so.0" to "libsqpulse.so",
    )

    fun isSupported(context: Context): Boolean =
        File(context.applicationInfo.nativeLibraryDir, "libsqlaunch.so").exists()

    fun prepare(context: Context): Paths? {
        if (!isSupported(context)) return null
        val appContext = context.applicationContext
        val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
        val workDir = File(appContext.filesDir, "sonora/soloist-runtime").apply { mkdirs() }
        val libDir = File(workDir, "lib")
        val caPem = File(workDir, "ca.pem")
        val tmpDir = File(appContext.cacheDir, "soloist-tmp").apply { mkdirs() }
        val pcmFifo = File(workDir, "pcm.fifo")

        linkLibraries(nativeDir, libDir, workDir)
        writeCertificates(caPem)
        writeResolver(appContext, workDir)
        registerNetworkCallback(appContext, workDir)
        ensureFifo(pcmFifo)

        return Paths(
            nativeLibDir = nativeDir.absolutePath,
            libDir = libDir.absolutePath,
            caPem = caPem.absolutePath,
            workDir = workDir.absolutePath,
            tmpDir = tmpDir.absolutePath,
            pcmFifo = pcmFifo.absolutePath,
        )
    }

    private fun linkLibraries(nativeDir: File, libDir: File, workDir: File) {
        val marker = File(workDir, "runtime.version")
        if (marker.exists() && marker.readText() == nativeDir.path && File(libDir, "libc.so.6").exists()) {
            return
        }
        libDir.deleteRecursively()
        libDir.mkdirs()
        LINKS.forEach { (name, installed) ->
            runCatching {
                Os.symlink(File(nativeDir, installed).path, File(libDir, name).path)
            }.onFailure { Log.w(TAG, "symlink failed for $name: $it") }
        }
        marker.writeText(nativeDir.path)
    }

    private fun writeCertificates(out: File) {
        val dirs = listOf(File("/apex/com.android.conscrypt/cacerts"), File("/system/etc/security/cacerts"))
        val source = dirs.firstOrNull { it.isDirectory && !it.list().isNullOrEmpty() } ?: return
        val newest = source.listFiles().orEmpty().maxOfOrNull { it.lastModified() } ?: 0L
        if (out.exists() && out.length() > 0L && out.lastModified() >= newest) return
        val pem = StringBuilder()
        source.listFiles().orEmpty().sortedBy { it.name }.forEach { file ->
            val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
            val begin = text.indexOf("-----BEGIN CERTIFICATE-----")
            val end = text.indexOf("-----END CERTIFICATE-----")
            if (begin >= 0 && end > begin) {
                pem.append(text, begin, end + 25).append('\n')
            }
        }
        if (pem.isNotEmpty()) out.writeText(pem.toString())
    }

    private fun writeResolver(context: Context, workDir: File) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val linkProps = cm?.getLinkProperties(cm.activeNetwork)
        writeResolverFromLink(linkProps, workDir)
    }

    private fun writeResolverFromLink(linkProps: LinkProperties?, workDir: File) {
        val servers = linkProps?.dnsServers
            .orEmpty()
            .sortedBy { if (it is Inet4Address) 0 else 1 }
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .ifEmpty { listOf("1.1.1.1", "8.8.8.8") }
        runCatching {
            File(workDir, "r").writeText(servers.joinToString("") { "nameserver $it\n" })
        }.onFailure { Log.w(TAG, "cannot write resolv.conf: $it") }
    }

    private fun registerNetworkCallback(context: Context, workDir: File) {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    writeResolverFromLink(cm.getLinkProperties(network), workDir)
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    writeResolverFromLink(linkProperties, workDir)
                }
            })
        }.onFailure { Log.w(TAG, "cannot register network callback: $it") }
    }

    private fun ensureFifo(pcmFifo: File) {
        if (pcmFifo.exists()) {
            val isFifo = runCatching { (Os.stat(pcmFifo.path).st_mode and 0xF000) == 0x1000 }.getOrDefault(false)
            if (isFifo) return
            pcmFifo.delete()
        }
        runCatching {
            Os.mkfifo(pcmFifo.path, 0x180)
        }.onFailure { Log.w(TAG, "mkfifo failed: $it") }
    }
}
