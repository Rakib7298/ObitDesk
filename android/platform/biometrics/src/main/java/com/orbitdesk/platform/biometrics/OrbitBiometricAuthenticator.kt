package com.orbitdesk.platform.biometrics

import android.content.Context
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

enum class BiometricAvailability {
    Available,
    NotEnrolled,
    NoHardware,
    Unavailable,
}

sealed interface BiometricAuthResult {
    data object Succeeded : BiometricAuthResult
    data object Cancelled : BiometricAuthResult
    data class Failed(val errorCode: Int, val message: String) : BiometricAuthResult
}

/**
 * Wrapper around AndroidX `BiometricPrompt` enforcing Class 3 (`BIOMETRIC_STRONG`) authentication.
 */
class OrbitBiometricAuthenticator(
    private val context: Context,
) {
    private val authenticators: Int = BiometricManager.Authenticators.BIOMETRIC_STRONG

    fun checkAvailability(): BiometricAvailability =
        when (BiometricManager.from(context).canAuthenticate(authenticators)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NotEnrolled
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE -> BiometricAvailability.NoHardware
            else -> BiometricAvailability.Unavailable
        }

    fun authenticate(
        activity: FragmentActivity,
        title: String = "Unlock OrbitDesk Vault",
        subtitle: String = "Confirm your identity using strong biometrics",
        negativeButtonText: String = "Use PIN",
        onResult: (BiometricAuthResult) -> Unit,
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                onResult(BiometricAuthResult.Succeeded)
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                if (errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                    errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.ERROR_CANCELED
                ) {
                    onResult(BiometricAuthResult.Cancelled)
                } else {
                    onResult(BiometricAuthResult.Failed(errorCode, errString.toString()))
                }
            }
        }

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negativeButtonText)
            .setAllowedAuthenticators(authenticators)
            .build()

        BiometricPrompt(activity, executor, callback).authenticate(promptInfo)
    }
}
