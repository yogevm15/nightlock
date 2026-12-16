package com.yogev.nightlock

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountsParserTest {
    // Shape follows AccountManagerService.dump + RegisteredServicesCache.dump (AOSP).
    private val dump = """
User UserInfo{0:Owner:c13}:
  Accounts: 2
    Account {name=someone@gmail.com, type=com.google}
    Account {name=+972500000000, type=com.google.android.apps.tachyon}

  AccountId, Action_Type, timestamp, UID, TableName, Key
  Account {name=ignored@debug.table, type=com.google}

  Active Sessions: 0

  RegisteredServicesCache: 3 services
    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/com.google.android.gms.auth.authenticator.GoogleAuthenticatorService}, uid 10140
    ServiceInfo: AuthenticatorDescription {type=com.google.android.apps.tachyon}, ComponentInfo{com.google.android.apps.tachyon/com.google.android.apps.tachyon.registration.AuthenticatorService}, uid 10190
    ServiceInfo: AuthenticatorDescription {type=com.whatsapp}, ComponentInfo{com.whatsapp/com.whatsapp.accountsync.AccountAuthenticatorService}, uid 10230

User UserInfo{11:Private space:1090}:
  Accounts: 1
    Account {name=WhatsApp, type=com.whatsapp}

  RegisteredServicesCache: 1 services
    ServiceInfo: AuthenticatorDescription {type=com.whatsapp}, ComponentInfo{com.whatsapp/com.whatsapp.accountsync.AccountAuthenticatorService}, uid 1110230
""".trimIndent()

    @Test fun findsAccountsOnAllUsers_withOwningApps_andIgnoresDebugTable() {
        val found = ShizukuSetup.parseAccounts(dump)
        assertEquals(
            listOf(
                ShizukuSetup.FoundAccount(0, "Owner", "someone@gmail.com", "com.google", "com.google.android.gms"),
                ShizukuSetup.FoundAccount(0, "Owner", "+972500000000", "com.google.android.apps.tachyon", "com.google.android.apps.tachyon"),
                ShizukuSetup.FoundAccount(11, "Private space", "WhatsApp", "com.whatsapp", "com.whatsapp"),
            ),
            found,
        )
    }

    @Test fun skipsAccountsOfDisabledApps() {
        // Instagram turned off: its account stays in the database but its authenticator is gone.
        val d = """
User UserInfo{0:Owner:c13}:
  Accounts: 2
    Account {name=someone@gmail.com, type=com.google}
    Account {name=me, type=com.instagram.android}

  RegisteredServicesCache: 1 services
    ServiceInfo: AuthenticatorDescription {type=com.google}, ComponentInfo{com.google.android.gms/x.Auth}, uid 10140
""".trimIndent()
        assertEquals(listOf(ShizukuSetup.FoundAccount(0, "Owner", "someone@gmail.com", "com.google", "com.google.android.gms")),
            ShizukuSetup.parseAccounts(d))
    }

    @Test fun redactHidesNamesAndEmails() {
        val r = ShizukuSetup.redact("Account {name=someone@gmail.com, type=com.google}\nuser a.b@example.co.il said hi")
        assertEquals("Account {name=…, type=com.google}\nuser …@… said hi", r)
    }

    @Test fun noAccounts() {
        assertEquals(emptyList<ShizukuSetup.FoundAccount>(),
            ShizukuSetup.parseAccounts("User UserInfo{0:Owner:c13}:\n  Accounts: 0\n"))
    }
}
