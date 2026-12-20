// Typed NFC error codes for pure-Kotlin engines, formatted into localized
// strings at the Android UI boundary without coupling engines to Context.
//
// SPDX-License-Identifier: GPL-3.0-or-later

package com.farmacia.pm3android.nfc

import android.content.Context
import com.farmacia.pm3android.R
import java.io.IOException

enum class NfcErrorCode {
    TAG_LOST_AUTH,
    TAG_LOST_READ,
    TAG_LOST_WRITE,
    TAG_LOST_VALUE,
    TAG_NOT_CLASSIC,
    TAG_NOT_ISODEP,
    TAG_NOT_NFCA,
    TAG_NOT_NFCV,
    TAG_NOT_NFCF,
    TAG_NOT_NFCB,
    TAG_CONNECT_FAILED,
    EMPTY_RESPONSE,
    T2_NO_GET_VERSION,
    T2_UNKNOWN_VERSION,
    T2_UNKNOWN_SIZE,
    T2_CFGLCK,
    T2_AUTHLIM_NEED_PWD,
    T2_PWD_MISSING_OR_REJECTED,
    T2_PWD_AUTH_VERIFY_FAILED,
    T2_PACK_MISMATCH,
    T2_REAUTH_FAILED,
    T2_READBACK_FAILED,
    T2_WRITE_REJECTED,
    MFU_NEEDS_PASSWORD,
    MFU_READ_SHORT_RESPONSE,
    ISO15693_PWD_REJECTED_NXP,
    ISO15693_PWD_REJECTED_ST,
    ISO15693_BLOCK0_UNREADABLE,
    ISO15693_READ_INTERRUPTED,
    DESFIRE_LEGACY_MAC_UNSUPPORTED,
    DESFIRE_STATUS_ERROR,
    DESFIRE_MAC_SHORT,
    DESFIRE_MAC_INVALID,
    DESFIRE_KEY_REJECTED,
    DESFIRE_RNDA_LENGTH,
    DESFIRE_VERIFY_FAILED,
    DESFIRE_TAG_NO_CONFIRM,
    DESFIRE_RECORD_LIMIT,
    PLUS_RNDA_LENGTH,
    PLUS_TAG_NO_CONFIRM,
    PLUS_STATUS_ERROR,
    PLUS_FRAME_SIZE,
}

interface CodedNfcError {
    val errorCode: NfcErrorCode?
    val errorArgs: List<Any>
}

class NfcIoException(
    message: String,
    override val errorCode: NfcErrorCode? = null,
    override val errorArgs: List<Any> = emptyList(),
    cause: Throwable? = null,
) : IOException(message, cause), CodedNfcError

object NfcErrorFormatter {

    fun format(context: Context, throwable: Throwable): String {
        if (throwable is CodedNfcError) {
            val code = throwable.errorCode
            if (code != null) {
                val resId = stringResFor(code)
                val args = throwable.errorArgs
                return if (args.isEmpty()) {
                    context.getString(resId)
                } else {
                    context.getString(resId, *args.toTypedArray())
                }
            }
        }
        return throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
    }

    private fun stringResFor(code: NfcErrorCode): Int = when (code) {
        NfcErrorCode.TAG_LOST_AUTH -> R.string.nfc_err_tag_lost_auth
        NfcErrorCode.TAG_LOST_READ -> R.string.nfc_err_tag_lost_read
        NfcErrorCode.TAG_LOST_WRITE -> R.string.nfc_err_tag_lost_write
        NfcErrorCode.TAG_LOST_VALUE -> R.string.nfc_err_tag_lost_value
        NfcErrorCode.TAG_NOT_CLASSIC -> R.string.nfc_err_not_classic
        NfcErrorCode.TAG_NOT_ISODEP -> R.string.nfc_err_not_isodep
        NfcErrorCode.TAG_NOT_NFCA -> R.string.nfc_err_not_nfca
        NfcErrorCode.TAG_NOT_NFCV -> R.string.nfc_err_not_nfcv
        NfcErrorCode.TAG_NOT_NFCF -> R.string.nfc_err_not_nfcf
        NfcErrorCode.TAG_NOT_NFCB -> R.string.nfc_err_not_nfcb
        NfcErrorCode.TAG_CONNECT_FAILED -> R.string.nfc_err_connect_failed
        NfcErrorCode.EMPTY_RESPONSE -> R.string.nfc_err_empty_response
        NfcErrorCode.T2_NO_GET_VERSION -> R.string.nfc_err_t2_no_get_version
        NfcErrorCode.T2_UNKNOWN_VERSION -> R.string.nfc_err_t2_unknown_version
        NfcErrorCode.T2_UNKNOWN_SIZE -> R.string.nfc_err_t2_unknown_size
        NfcErrorCode.T2_CFGLCK -> R.string.nfc_err_t2_cfglck
        NfcErrorCode.T2_AUTHLIM_NEED_PWD -> R.string.nfc_err_t2_authlim_need_pwd
        NfcErrorCode.T2_PWD_MISSING_OR_REJECTED -> R.string.nfc_err_t2_pwd_rejected
        NfcErrorCode.T2_PWD_AUTH_VERIFY_FAILED -> R.string.nfc_err_t2_pwd_verify_failed
        NfcErrorCode.T2_PACK_MISMATCH -> R.string.nfc_err_t2_pack_mismatch
        NfcErrorCode.T2_REAUTH_FAILED -> R.string.nfc_err_t2_reauth_failed
        NfcErrorCode.T2_READBACK_FAILED -> R.string.nfc_err_t2_readback_failed
        NfcErrorCode.T2_WRITE_REJECTED -> R.string.nfc_err_t2_write_rejected
        NfcErrorCode.MFU_NEEDS_PASSWORD -> R.string.nfc_err_mfu_needs_password
        NfcErrorCode.MFU_READ_SHORT_RESPONSE -> R.string.nfc_err_mfu_read_short
        NfcErrorCode.ISO15693_PWD_REJECTED_NXP -> R.string.nfc_err_iso15693_pwd_nxp
        NfcErrorCode.ISO15693_PWD_REJECTED_ST -> R.string.nfc_err_iso15693_pwd_st
        NfcErrorCode.ISO15693_BLOCK0_UNREADABLE -> R.string.nfc_err_iso15693_block0
        NfcErrorCode.ISO15693_READ_INTERRUPTED -> R.string.nfc_err_iso15693_interrupted
        NfcErrorCode.DESFIRE_LEGACY_MAC_UNSUPPORTED -> R.string.nfc_err_desfire_legacy_mac
        NfcErrorCode.DESFIRE_STATUS_ERROR -> R.string.nfc_err_desfire_status
        NfcErrorCode.DESFIRE_MAC_SHORT -> R.string.nfc_err_desfire_mac_short
        NfcErrorCode.DESFIRE_MAC_INVALID -> R.string.nfc_err_desfire_mac_invalid
        NfcErrorCode.DESFIRE_KEY_REJECTED -> R.string.nfc_err_desfire_key_rejected
        NfcErrorCode.DESFIRE_RNDA_LENGTH -> R.string.nfc_err_desfire_rnda_length
        NfcErrorCode.DESFIRE_VERIFY_FAILED -> R.string.nfc_err_desfire_verify_failed
        NfcErrorCode.DESFIRE_TAG_NO_CONFIRM -> R.string.nfc_err_desfire_tag_no_confirm
        NfcErrorCode.DESFIRE_RECORD_LIMIT -> R.string.nfc_err_desfire_record_limit
        NfcErrorCode.PLUS_RNDA_LENGTH -> R.string.nfc_err_plus_rnda_length
        NfcErrorCode.PLUS_TAG_NO_CONFIRM -> R.string.nfc_err_plus_tag_no_confirm
        NfcErrorCode.PLUS_STATUS_ERROR -> R.string.nfc_err_plus_status
        NfcErrorCode.PLUS_FRAME_SIZE -> R.string.nfc_err_plus_frame_size
    }
}
