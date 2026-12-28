package app.ritela.data

import app.ritela.data.sync.SyncEnvelopeCodec
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec
import org.json.JSONObject

/** The fragment is shared explicitly. Never log it or include it in a relay request. */
internal class InviteLink private constructor(private val secret: ByteArray) {
    val slot = SyncEnvelopeCodec.digest(secret)
    private val key = SecretKeySpec(secret, "AES")
    fun url(origin: String) = "$origin/invite#" + secret.joinToString("") { "%02x".format(it) }

    fun wrap(keys: LocalPartnerKeys) =
        PartnerCrypto.b64(PartnerCrypto.wrap(PartnerCrypto.publicKey(keys.identityPublic), secret))

    private fun seal(body: String): String {
        val iv = PartnerCrypto.random(12)
        return PartnerCrypto.b64(
            iv + PartnerCrypto.crypt(Cipher.ENCRYPT_MODE, key, iv, slot, body.toByteArray())
        )
    }

    suspend fun offer(
        repository: PartnerRepository,
        name: String,
        peer: PairInvitation? = null
    ): String {
        val local = repository.identity()
        val envelope = JSONObject(repository.invitation(name))
        val body = JSONObject(envelope.getString("body")).put("link", slot)
        require(body.has("relay"))
        peer?.let { body.put("confirmed", pairingContext(local, it)) }
        val raw = body.toString()
        val signature = PartnerCrypto.sign(PartnerCrypto.privateKey(local.devicePrivate, "EC"), raw)
        return seal(JSONObject().put("body", raw).put("signature", signature).toString())
    }

    suspend fun inspect(repository: PartnerRepository, ciphertext: String): PairInvitation {
        require(ciphertext.length in 32..14000)
        val data = PartnerCrypto.bytes(ciphertext)
        val raw = PartnerCrypto.crypt(
            Cipher.DECRYPT_MODE,
            key,
            data.copyOfRange(0, 12),
            slot,
            data.copyOfRange(12, data.size)
        )
        val text = String(raw, Charsets.UTF_8)
        require(JSONObject(JSONObject(text).getString("body")).getString("link") == slot)
        val invite = repository.inspectInvitation(text)
        require(invite.version == 2 && invite.relayOffer != null)
        require(
            invite.confirmation == null ||
                invite.confirmation == pairingContext(repository.identity(), invite)
        )
        return invite
    }

    companion object {
        fun create() = InviteLink(PartnerCrypto.random(32))
        fun parse(origin: String, url: String): InviteLink? {
            if (origin.isBlank() || !url.startsWith("$origin/invite#")) return null
            val hex = url.substringAfter('#')
            if (!hex.matches(Regex("[a-f0-9]{64}"))) return null
            return InviteLink(hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray())
        }
        fun restore(keys: LocalPartnerKeys, wrapped: String): InviteLink {
            val secret = PartnerCrypto.unwrap(
                PartnerCrypto.privateKey(keys.identityPrivate, "RSA"),
                PartnerCrypto.bytes(wrapped)
            )
            return InviteLink(secret.also { require(it.size == 32) })
        }
    }
}
