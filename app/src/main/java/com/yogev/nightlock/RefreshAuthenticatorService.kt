package com.yogev.nightlock

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder

/**
 * A do-nothing account type. Android caches whether the phone has accounts that block device-owner
 * setup and only re-checks when an account is added or removed. Hiding accounts by turning their
 * app off doesn't count as a change, so NightLock adds and removes one of these to force a re-check.
 */
class RefreshAuthenticatorService : Service() {
    private val authenticator by lazy { Authenticator(this) }
    override fun onBind(intent: Intent): IBinder = authenticator.iBinder

    private class Authenticator(ctx: Context) : AbstractAccountAuthenticator(ctx) {
        private fun unsupported(): Bundle = Bundle().apply {
            putInt(AccountManager.KEY_ERROR_CODE, AccountManager.ERROR_CODE_UNSUPPORTED_OPERATION)
            putString(AccountManager.KEY_ERROR_MESSAGE, "NightLock setup account")
        }
        override fun editProperties(r: AccountAuthenticatorResponse?, type: String?) = unsupported()
        override fun addAccount(r: AccountAuthenticatorResponse?, type: String?, token: String?,
                                features: Array<out String>?, options: Bundle?) = unsupported()
        override fun confirmCredentials(r: AccountAuthenticatorResponse?, a: Account?, o: Bundle?) = unsupported()
        override fun getAuthToken(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?) = unsupported()
        override fun getAuthTokenLabel(t: String?): String? = null
        override fun updateCredentials(r: AccountAuthenticatorResponse?, a: Account?, t: String?, o: Bundle?) = unsupported()
        override fun hasFeatures(r: AccountAuthenticatorResponse?, a: Account?, features: Array<out String>?) =
            // Compatible with device-owner setup, in case Android checks while it briefly exists.
            Bundle().apply {
                putBoolean(AccountManager.KEY_BOOLEAN_RESULT,
                    features.orEmpty().all { it == "android.account.DEVICE_OR_PROFILE_OWNER_ALLOWED" })
            }
    }

    companion object {
        const val TYPE = "com.yogev.nightlock.setup"

        /** Adds and removes a NightLock account, which makes Android re-check accounts. */
        fun nudge(ctx: Context) {
            val am = AccountManager.get(ctx)
            val a = Account("NightLock setup", TYPE)
            am.addAccountExplicitly(a, null, null)
            removeLeftovers(ctx)
        }

        /** Removes any NightLock setup account, which would itself block device-owner setup. */
        fun removeLeftovers(ctx: Context) {
            val am = AccountManager.get(ctx)
            am.getAccountsByType(TYPE).forEach { am.removeAccountExplicitly(it) }
        }
    }
}
