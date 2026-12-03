package com.listamia.app.sync

import com.listamia.app.data.TaskSyncEdit
import com.listamia.app.data.NoteEdit
import com.listamia.app.data.CatalogEdit
import com.listamia.app.data.AttachmentPacket
import com.listamia.app.data.AttachmentRename
import com.listamia.app.data.SharedAttachment
import com.listamia.app.data.validSharedAttachment
import com.listamia.app.data.WindowsTaskSync
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlinx.serialization.json.Json

internal class LanProbe private constructor(
    private val server: SSLServerSocket,
    private val active: AtomicReference<Socket?>,
    private val host: String,
    private val fingerprint: ByteArray,
    private val access: LanPhoneAccess,
    private val lastContact: AtomicLong,
    private val lastExchange: AtomicLong,
) : AutoCloseable {
    fun newPairingCode(): LanPairingCode {
        val port = server.localPort
        val token = access.issue()
        val pin = HexFormat.of().formatHex(fingerprint)
        val encoded = ByteBuffer.allocate(70)
        host.split('.').forEach { encoded.put(it.toInt().toByte()) }
        encoded.putShort(port.toShort()).put(fingerprint).put(Base64.getUrlDecoder().decode(token))
        val qr = "L2." + Base64.getUrlEncoder().withoutPadding().encodeToString(encoded.array())
        return LanPairingCode("$PROTOCOL|$host|$port|$pin|$token", qr)
    }
    fun hasInvitation(): Boolean = access.hasInvitation()
    fun cancelInvitation() = access.cancelInvitation()
    fun hasPhone(): Boolean = access.hasPhone()
    fun removePhone() { access.removePhone(); lastContact.set(0L); lastExchange.set(0L) }
    fun lastContactMillis(): Long = lastContact.get()
    fun lastExchangeMillis(): Long = lastExchange.get()

    override fun close() {
        access.cancelInvitation()
        runCatching { server.close() }
        runCatching { active.getAndSet(null)?.close() }
    }

    companion object {
        const val PORT = 38444
        private const val PROTOCOL = "listamia-lan-v2"

        fun start(host: String, pfx: Path, password: CharArray, tasks: LanTaskStore?, access: LanPhoneAccess, diary: WindowsTaskSync, port: Int = PORT): LanProbe {
            require(Files.size(pfx) in 1..65536) { "Неверный размер файла сертификата" }
            val keys = KeyStore.getInstance("PKCS12")
            Files.newInputStream(pfx).use { keys.load(it, password) }
            return start(host, keys, password, tasks, access, diary, port)
        }

        fun start(host: String, keys: KeyStore, password: CharArray, tasks: LanTaskStore?, access: LanPhoneAccess,
            diary: WindowsTaskSync, port: Int = PORT): LanProbe {
            require(host.matches(Regex("[0-9.]{7,15}"))) { "Укажите локальный IPv4-адрес ПК" }
            val address = InetAddress.getByName(host)
            require(address.hostAddress == host && address.isSiteLocalAddress && NetworkInterface.getByInetAddress(address) != null) {
                "Указанный адрес должен принадлежать этому ПК в локальной сети"
            }
            val alias = keys.aliases().toList().filter(keys::isKeyEntry).singleOrNull()
                ?: error("Файл должен содержать один ключ сервера")
            val leaf = keys.getCertificate(alias) as X509Certificate
            leaf.checkValidity()
            require(leaf.subjectAlternativeNames.orEmpty().any { it[0] == 7 && it[1] == host }) {
                "Сертификат выпущен для другого адреса ПК"
            }
            val manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
                init(keys, password)
            }
            val context = SSLContext.getInstance("TLS").apply { init(manager.keyManagers, null, null) }
            val pin = sha256(leaf.publicKey.encoded)
            val server = context.serverSocketFactory.createServerSocket() as SSLServerSocket
            val active = AtomicReference<Socket?>()
            val lastContact = AtomicLong(0L)
            val lastExchange = AtomicLong(0L)
            try {
                server.bind(InetSocketAddress(address, port), 8)
                thread(isDaemon = true, name = "Listamia LAN connection check") {
                    acceptChecks(server, active, access, tasks, diary, lastContact, lastExchange)
                }
            } catch (error: Exception) {
                server.close()
                throw error
            }
            return LanProbe(server, active, host, pin, access, lastContact, lastExchange)
        }

        private fun acceptChecks(server: SSLServerSocket, active: AtomicReference<Socket?>, access: LanPhoneAccess, tasks: LanTaskStore?, diary: WindowsTaskSync, lastContact: AtomicLong, lastExchange: AtomicLong) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: IOException) { break }
                active.set(client)
                try {
                    client.use {
                        if (server.isClosed) return
                        it.soTimeout = 5000
                        val input = DataInputStream(it.getInputStream())
                        val output = DataOutputStream(it.getOutputStream())
                        when (input.read()) {
                            1 -> {
                                val accepted = access.allows(input.readUTF())
                                output.writeByte(if (accepted) 1 else 0)
                                output.flush()
                                if (accepted) {
                                    lastContact.set(System.currentTimeMillis())
                                    exchangeTask(input, output, tasks, diary, lastExchange)
                                }
                            }
                            2 -> {
                                val accepted = access.enroll(input.readUTF(), input.readUTF())
                                if (accepted) { lastContact.set(System.currentTimeMillis()); lastExchange.set(0L) }
                                output.writeByte(if (accepted) 1 else 0)
                                output.flush()
                            }
                        }
                    }
                } catch (_: IOException) {
                    // A client can disconnect at any point in the check.
                } catch (_: IllegalArgumentException) {
                    // Invalid task data invalidates only this request.
                } catch (_: java.sql.SQLException) {
                    // Interrupted operations can be retried by the peer.
                } finally {
                    active.compareAndSet(client, null)
                }
            }
            runCatching { server.close() }
        }

        private fun exchangeTask(input: DataInputStream, output: DataOutputStream, tasks: LanTaskStore?, diary: WindowsTaskSync, lastExchange: AtomicLong) {
            val command = input.read()
            if (command in 11..16) {
                val epoch = input.readUTF()
                when (command) {
                    11 -> writeFrame(output, Json.encodeToString(diary.listAttachments(epoch, input.readUTF())))
                    12 -> {
                        val file = diary.readAttachment(epoch, input.readUTF())
                        if (file == null) output.writeInt(0)
                        else {
                            writeFrame(output, Json.encodeToString(file.first))
                            output.write(file.second)
                        }
                    }
                    14, 15, 16 -> {
                        val size = input.readInt()
                        require(size in 1..8192)
                        val payload = ByteArray(size).also(input::readFully)
                        val request = payload.decodeToString()
                        val response = when (command) {
                            14 -> Json.encodeToString(diary.renameAttachment(epoch, Json.decodeFromString<AttachmentRename>(request)))
                            15 -> Json.encodeToString(diary.attachmentDeletions(epoch, Json.decodeFromString<List<String>>(request)))
                            else -> Json.encodeToString(diary.deleteReviewedAttachment(epoch, Json.decodeFromString<SharedAttachment>(request)))
                        }
                        writeFrame(output, response)
                    }
                    else -> {
                        val headerSize = input.readInt()
                        require(headerSize in 1..8192)
                        val header = ByteArray(headerSize).also(input::readFully)
                        val packet = Json.decodeFromString<AttachmentPacket>(header.decodeToString())
                        require(validSharedAttachment(packet.metadata))
                        val body = ByteArray(packet.metadata.bytes.toInt()).also(input::readFully)
                        writeFrame(output, Json.encodeToString(diary.writeAttachment(epoch, packet, body)))
                    }
                }
                output.flush()
                lastExchange.set(System.currentTimeMillis())
                return
            }
            if (command == 9 || command == 10) {
                val response = if (command == 9) diary.pullCatalog() else {
                    val size = input.readInt()
                    require(size in 1..100_000)
                    val payload = ByteArray(size).also(input::readFully)
                    diary.pushCatalog(Json.decodeFromString<CatalogEdit>(payload.decodeToString()))
                }
                val payload = Json.encodeToString(response).toByteArray()
                output.writeInt(payload.size)
                output.write(payload)
                output.flush()
                lastExchange.set(System.currentTimeMillis())
                return
            }
            if (command in 6..8) {
                val response = when (command) {
                    6 -> diary.pullNotes(input.readLong())
                    8 -> diary.lookupNote(input.readLong())
                    else -> {
                        val epoch = input.readUTF()
                        val size = input.readInt()
                        require(size in 1..900_000)
                        val payload = ByteArray(size).also(input::readFully)
                        diary.pushNote(epoch, Json.decodeFromString<NoteEdit>(payload.decodeToString()))
                    }
                }
                val payload = Json.encodeToString(response).toByteArray()
                output.writeInt(payload.size)
                output.write(payload)
                output.flush()
                lastExchange.set(System.currentTimeMillis())
                return
            }
            if (command in 3..5) {
                val response = when (command) {
                    3 -> diary.pull(input.readLong())
                    5 -> diary.lookup(input.readUTF())
                    else -> {
                        val epoch = input.readUTF()
                        val size = input.readInt()
                        require(size in 1..900_000)
                        val payload = ByteArray(size).also(input::readFully)
                        diary.push(epoch, Json.decodeFromString<TaskSyncEdit>(payload.decodeToString()))
                    }
                }
                val payload = Json.encodeToString(response).toByteArray()
                output.writeInt(payload.size)
                output.write(payload)
                output.flush()
                lastExchange.set(System.currentTimeMillis())
                return
            }
            if (tasks == null) return
            val result = when (command) {
                1 -> LanTaskResult(tasks.snapshot())
                2 -> tasks.apply(LanTaskEdit(input.readUTF(), input.readUTF(), input.readLong(), input.readUTF()))
                else -> return
            }
            output.writeByte(if (result.conflict) 1 else 0)
            output.writeUTF(result.task.storeId)
            output.writeLong(result.task.revision)
            output.writeUTF(result.task.title)
            output.flush()
        }

        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

        private fun writeFrame(output: DataOutputStream, response: String) {
            val payload = response.encodeToByteArray()
            output.writeInt(payload.size)
            output.write(payload)
        }
    }
}

internal data class LanPairingCode(val manual: String, val qr: String)
