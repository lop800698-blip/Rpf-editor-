package com.example.rpf.encryption

import com.example.rpf.model.RpfConstants
import com.example.rpf.model.RpfEncryptionType
import com.example.rpf.model.RpfHeader

data class EncryptionAssessment(
    val type: RpfEncryptionType,
    val rawHex: String,
    val canParseToc: Boolean,
    val canExtractEntries: Boolean,
    val canRebuildArchive: Boolean,
    val reason: String
)

/**
 * Inspects RPF7 header and entry encryption flags without guessing or fabricating decryption keys.
 */
object RpfEncryptionDetector {

    fun detect(header: RpfHeader): EncryptionAssessment {
        val hex = "0x" + header.rawEncryption.toUInt().toString(16).uppercase().padStart(8, '0')
        if (!header.isLittleEndian) {
            return EncryptionAssessment(
                type = header.encryptionType,
                rawHex = hex,
                canParseToc = false,
                canExtractEntries = false,
                canRebuildArchive = false,
                reason = "Big-endian console RPF7 archive detected (PS3/Xbox 360). Android ports use little-endian RPF7."
            )
        }
        return when (header.encryptionType) {
            RpfEncryptionType.NONE -> EncryptionAssessment(
                type = RpfEncryptionType.NONE,
                rawHex = hex,
                canParseToc = true,
                canExtractEntries = true,
                canRebuildArchive = true,
                reason = "Unencrypted RPF7 archive ($hex). Full read, extract, edit, and rebuild supported."
            )
            RpfEncryptionType.OPEN -> EncryptionAssessment(
                type = RpfEncryptionType.OPEN,
                rawHex = hex,
                canParseToc = true,
                canExtractEntries = true,
                canRebuildArchive = true,
                reason = "OPEN mod-ready header ($hex). Full read, extract, edit, and rebuild supported."
            )
            RpfEncryptionType.AES -> EncryptionAssessment(
                type = RpfEncryptionType.AES,
                rawHex = hex,
                canParseToc = false,
                canExtractEntries = false,
                canRebuildArchive = false,
                reason = "AES-256 encrypted archive ($hex). Proprietary GTA V keys are not included; decryption is unsupported."
            )
            RpfEncryptionType.NG -> EncryptionAssessment(
                type = RpfEncryptionType.NG,
                rawHex = hex,
                canParseToc = false,
                canExtractEntries = false,
                canRebuildArchive = false,
                reason = "Rockstar NG cipher ($hex). Next-Gen key tables are not included; decryption is unsupported."
            )
            RpfEncryptionType.UNKNOWN -> EncryptionAssessment(
                type = RpfEncryptionType.UNKNOWN,
                rawHex = hex,
                canParseToc = false,
                canExtractEntries = false,
                canRebuildArchive = false,
                reason = "Unknown encryption identifier ($hex). Refusing to guess cipher to prevent data corruption."
            )
        }
    }

    fun formatHex(value: Int): String =
        "0x" + value.toUInt().toString(16).uppercase().padStart(8, '0')

    fun isUnencryptedHeaderValue(raw: Int): Boolean =
        raw == RpfConstants.ENCRYPTION_NONE || raw == RpfConstants.ENCRYPTION_OPEN
}
