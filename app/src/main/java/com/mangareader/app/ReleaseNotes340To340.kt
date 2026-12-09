package com.mangareader.app

internal val releaseNotes340To340 = listOf(
    ReleaseNote(
        code = 340,
        name = "0.340",
        header = "Encrypted backups, extension signing checks and safer HTTP",
        body = """
            • Backups are now encrypted. Manual backups ask for a password (at least 8 characters); there is no way to recover a backup if the password is forgotten. Automatic backups are encrypted with a key that never leaves this device, so they restore only on this installation; use a password backup to move to a new phone. Older unencrypted backups can still be restored and are marked as unencrypted.
            • Android's own cloud backup no longer copies Yomu data (it included source logins and cookies). Phone-to-phone transfer still works.
            • Extensions are checked against the key they were first installed with. An extension installed outside Yomu, or signed by a different key, is not loaded until you review it in Extensions → Review and choose "Trust this key". Repositories without a declared signing key ask before each install.
            • Login headers are never sent to remote http:// sources, and cookies are withheld from them; local servers such as Komga or Kavita on your own network work as before. The Cloudflare challenge screen only opens remote sites over https.
            • Clearing Cloudflare clearance now really removes it, and the challenge screen no longer reports a page that failed to load as loaded.
            • A source setting that the extension rejects is no longer saved anyway.
        """.trimIndent(),
    ),
)
