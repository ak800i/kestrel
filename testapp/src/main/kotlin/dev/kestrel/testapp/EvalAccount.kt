package dev.kestrel.testapp

import android.accounts.AbstractAccountAuthenticator
import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Activity
import android.app.Service
import android.content.AbstractThreadedSyncAdapter
import android.content.BroadcastReceiver
import android.content.ContentProviderClient
import android.content.Context
import android.content.Intent
import android.content.SyncResult
import android.os.Bundle
import android.os.IBinder

/**
 * The evaluation's own calendar account (plan 9A): an account type of this app, with a calendar sync adapter, so that a
 * calendar app treats its calendars as those of any synced account. Google Calendar never shows a calendar of the type
 * `LOCAL`; it lists this account under Settings > Manage accounts > Non-Google accounts, where it is off until it is turned
 * on once on a device (docs/testing.md). `:tools:eval` adds the account for a run, writes its calendars as that account's
 * sync adapter and removes it afterwards; Android's calendar provider deletes an account's calendars when the account goes.
 * No other account is ever touched.
 */
object EvalAccount {
    const val TYPE = "dev.kestrel.testapp.eval"

    fun account(name: String) = Account(name, TYPE)
}

/** The account type's authenticator, which Android needs to hold the account. It signs nothing in and adds no account itself. */
class EvalAuthenticatorService : Service() {
    private val authenticator by lazy { Authenticator(this) }

    override fun onBind(intent: Intent?): IBinder = authenticator.iBinder

    private class Authenticator(context: Context) : AbstractAccountAuthenticator(context) {
        override fun editProperties(response: AccountAuthenticatorResponse?, accountType: String?): Bundle = unsupported()

        override fun addAccount(response: AccountAuthenticatorResponse?, accountType: String?, authTokenType: String?, requiredFeatures: Array<out String>?, options: Bundle?): Bundle =
            unsupported()

        override fun confirmCredentials(response: AccountAuthenticatorResponse?, account: Account?, options: Bundle?): Bundle = unsupported()

        override fun getAuthToken(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle = unsupported()

        override fun getAuthTokenLabel(authTokenType: String?): String = unsupported()

        override fun updateCredentials(response: AccountAuthenticatorResponse?, account: Account?, authTokenType: String?, options: Bundle?): Bundle = unsupported()

        override fun hasFeatures(response: AccountAuthenticatorResponse?, account: Account?, features: Array<out String>?): Bundle = unsupported()

        private fun unsupported(): Nothing = throw UnsupportedOperationException("The evaluation's account has no credentials.")
    }
}

/** The account type's calendar sync adapter. It syncs nothing: the evaluation writes the calendars itself, as this adapter. */
class EvalCalendarSyncService : Service() {
    private val adapter by lazy { Adapter(applicationContext) }

    override fun onBind(intent: Intent?): IBinder = adapter.syncAdapterBinder

    private class Adapter(context: Context) : AbstractThreadedSyncAdapter(context, false) {
        override fun onPerformSync(account: Account?, extras: Bundle?, authority: String?, provider: ContentProviderClient?, syncResult: SyncResult?) = Unit
    }
}

/**
 * Adds (`--es action add`) or removes (`--es action remove`) the evaluation's account `--es name`, or says whether it is
 * there (`--es action state`). Only a sender that holds DUMP, such as `adb shell am broadcast`, reaches it. The result data
 * says what happened: `added`, `exists`, `removed`, `absent`, `present` or `failed`, with the result code
 * [Activity.RESULT_OK] for all but `failed`.
 */
class EvalAccountReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val name = intent.getStringExtra(EXTRA_NAME)
        val accounts = AccountManager.get(context)
        val outcome = if (name.isNullOrBlank()) {
            FAILED
        } else {
            val account = EvalAccount.account(name)
            val present = account in accounts.getAccountsByType(EvalAccount.TYPE)
            when (intent.getStringExtra(EXTRA_ACTION)) {
                "add" -> when {
                    present -> "exists"
                    accounts.addAccountExplicitly(account, null, null) -> "added"
                    else -> FAILED
                }
                "remove" -> when {
                    !present -> "absent"
                    accounts.removeAccountExplicitly(account) -> "removed"
                    else -> FAILED
                }
                "state" -> if (present) "present" else "absent"
                else -> FAILED
            }
        }
        setResult(if (outcome == FAILED) Activity.RESULT_CANCELED else Activity.RESULT_OK, outcome, null)
    }

    private companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_NAME = "name"
        const val FAILED = "failed"
    }
}
