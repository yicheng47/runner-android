package com.wycstudios.runner.android.ui.i18n

import android.content.res.Resources
import com.wycstudios.runner.android.R
import com.wycstudios.runner.android.models.DirectEndpointValidationError
import com.wycstudios.runner.android.models.OriginValidationError
import com.wycstudios.runner.android.models.PairingUriError
import com.wycstudios.runner.android.models.SecretRedactor
import com.wycstudios.runner.android.services.channel.ChannelException
import com.wycstudios.runner.android.services.channel.ChannelReject
import com.wycstudios.runner.android.stores.AccountSignedOutReason

data class LocalValidationStrings(
    val pairingInvalidFormat: String = "Enter a valid runner://pair link.",
    val pairingUnsupportedVersion: String = "This pairing link uses an unsupported version.",
    val pairingInvalidFingerprint: String = "This pairing link has an invalid host fingerprint.",
    val pairingInvalidSecret: String = "This pairing link has an invalid pairing secret.",
    val pairingMissingRoute: String = "This pairing link does not include any connection route.",
    val pairingInvalidName: String = "This pairing link has an invalid computer name.",
    val pairingInvalidLan: String = "This pairing link has an invalid local network address.",
    val pairingInvalidTailscale: String = "This pairing link has an invalid Tailscale address.",
    val pairingInvalidPort: String = "This pairing link has an invalid port.",
    val pairingInvalidRelayHostId: String = "This pairing link has an invalid relay host ID.",
    val pairingInvalidOrigin: String = "This pairing link has an invalid relay service origin.",
    val pairingDuplicateParam: String = "This pairing link has duplicate parameters.",
    val originInvalid: String = "Enter a valid service origin.",
    val originDisallowedComponents: String = "Service origin must have no path, user info, query or fragment.",
    val originRequiresHttps: String = "Service origin must use HTTPS; explicit HTTP localhost is allowed.",
    val originRelayMismatch: String = "Pairing link relay origin does not match the signed-in account.",
    val originSavedAccountInvalid: String = "Saved account has an invalid origin.",
    val endpointInvalidHost: String = "Enter a valid IP address or hostname.",
    val endpointRelayNotManual: String = "Only direct routes can have a manual address.",
    val endpointInvalidPort: String = "Port must be between 1 and 65535.",
    val hubCodeExpired: String = "Sign-in code expired.",
    val hubRequestDenied: String = "Sign-in request was denied.",
    val hubSessionRevoked: String = "Session revoked. Sign in again to use Relay.",
) {
    companion object {
        fun fromResources(resources: Resources): LocalValidationStrings = LocalValidationStrings(
            pairingInvalidFormat = resources.getString(R.string.qr_invalid_link_error),
            pairingUnsupportedVersion = resources.getString(R.string.validation_pairing_unsupported_version),
            pairingInvalidFingerprint = resources.getString(R.string.validation_pairing_invalid_fingerprint),
            pairingInvalidSecret = resources.getString(R.string.validation_pairing_invalid_secret),
            pairingMissingRoute = resources.getString(R.string.validation_pairing_missing_route),
            pairingInvalidName = resources.getString(R.string.validation_pairing_invalid_name),
            pairingInvalidLan = resources.getString(R.string.validation_pairing_invalid_lan),
            pairingInvalidTailscale = resources.getString(R.string.validation_pairing_invalid_tailscale),
            pairingInvalidPort = resources.getString(R.string.validation_pairing_invalid_port),
            pairingInvalidRelayHostId = resources.getString(R.string.validation_pairing_invalid_relay_host_id),
            pairingInvalidOrigin = resources.getString(R.string.validation_pairing_invalid_origin),
            pairingDuplicateParam = resources.getString(R.string.validation_pairing_duplicate_param),
            originInvalid = resources.getString(R.string.validation_origin_invalid),
            originDisallowedComponents = resources.getString(R.string.validation_origin_disallowed_components),
            originRequiresHttps = resources.getString(R.string.validation_origin_requires_https),
            originRelayMismatch = resources.getString(R.string.validation_origin_relay_mismatch),
            originSavedAccountInvalid = resources.getString(R.string.validation_origin_saved_account_invalid),
            endpointInvalidHost = resources.getString(R.string.validation_endpoint_invalid_host),
            endpointRelayNotManual = resources.getString(R.string.validation_endpoint_relay_not_manual),
            endpointInvalidPort = resources.getString(R.string.validation_endpoint_invalid_port),
            hubCodeExpired = resources.getString(R.string.hub_sign_in_code_expired),
            hubRequestDenied = resources.getString(R.string.hub_sign_in_denied),
            hubSessionRevoked = resources.getString(R.string.hub_sign_in_session_revoked),
        )
    }
}

object LocalValidationMessages {

    fun isPairingPinLocked(error: Throwable?): Boolean {
        var cur = error
        while (cur != null) {
            if ((cur as? ChannelException)?.reject == ChannelReject.PinLocked) return true
            cur = cur.cause
        }
        return false
    }

    fun formatPairingUriError(
        error: PairingUriError,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String = when (error) {
        PairingUriError.InvalidFormat -> strings.pairingInvalidFormat
        PairingUriError.UnsupportedVersion -> strings.pairingUnsupportedVersion
        PairingUriError.InvalidFingerprint -> strings.pairingInvalidFingerprint
        PairingUriError.InvalidSecret -> strings.pairingInvalidSecret
        PairingUriError.MissingRoute -> strings.pairingMissingRoute
        PairingUriError.InvalidName -> strings.pairingInvalidName
        PairingUriError.InvalidLanAddress -> strings.pairingInvalidLan
        PairingUriError.InvalidTailscaleAddress -> strings.pairingInvalidTailscale
        PairingUriError.InvalidPort -> strings.pairingInvalidPort
        PairingUriError.InvalidRelayHostId -> strings.pairingInvalidRelayHostId
        PairingUriError.InvalidOrigin -> strings.pairingInvalidOrigin
        PairingUriError.DuplicateParameter -> strings.pairingDuplicateParam
    }

    fun resolvePairingError(
        error: PairingUriError?,
        rawMessage: String?,
        fallback: String,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String {
        if (error != null) return formatPairingUriError(error, strings)
        val trimmed = rawMessage?.takeIf { it.isNotBlank() }
        return if (trimmed != null) SecretRedactor.redact(trimmed) else fallback
    }

    fun formatOriginValidationError(
        error: OriginValidationError,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String = when (error) {
        OriginValidationError.InvalidFormat -> strings.originInvalid
        OriginValidationError.HasDisallowedComponents -> strings.originDisallowedComponents
        OriginValidationError.RequiresHttps -> strings.originRequiresHttps
        OriginValidationError.RelayOriginMismatch -> strings.originRelayMismatch
        OriginValidationError.SavedAccountInvalidOrigin -> strings.originSavedAccountInvalid
    }

    fun resolvePairingAttemptError(
        originError: OriginValidationError?,
        rawMessage: String?,
        fallback: String,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String {
        if (originError != null) return formatOriginValidationError(originError, strings)
        val trimmed = rawMessage?.takeIf { it.isNotBlank() }
        return if (trimmed != null) SecretRedactor.redact(trimmed) else fallback
    }

    fun formatAccountSignedOutError(
        reason: AccountSignedOutReason?,
        rawMessage: String?,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String? = when (reason) {
        is AccountSignedOutReason.InvalidOrigin -> formatOriginValidationError(reason.error, strings)
        AccountSignedOutReason.CodeExpired -> strings.hubCodeExpired
        AccountSignedOutReason.RequestDenied -> strings.hubRequestDenied
        AccountSignedOutReason.SessionRevoked -> strings.hubSessionRevoked
        null -> rawMessage?.takeIf { it.isNotBlank() }
    }

    fun formatDirectEndpointError(
        validationError: DirectEndpointValidationError?,
        rawMessage: String,
        strings: LocalValidationStrings = LocalValidationStrings(),
    ): String = when (validationError) {
        DirectEndpointValidationError.InvalidHost -> strings.endpointInvalidHost
        DirectEndpointValidationError.RelayNotManual -> strings.endpointRelayNotManual
        DirectEndpointValidationError.InvalidPort -> strings.endpointInvalidPort
        null -> rawMessage
    }
}
