Database files of the releases

Each file is the library database (library.db) that a release of the app made, with the library
described below in it. UpgradeFromReleasesTest opens every file with the code of today, lets it
upgrade, and checks that the library is still there. UpgradeFilesRulesTest fails when the version of
the database in LibraryStore.kt is higher than the newest file, so a new version cannot ship without
its file.

There is one file for each database version that a release shipped. A file is named
library-v<version>.db after the version of the database. The files of one version are alike, so a
version is made from the first release that had it. The SQL that creates the tables is the same in
every release of a version.

Files

library-v2.db  database version 2, made from OpenTune 0.1.0 (also shipped in 0.1.1 and 0.2.0)
  package io.github.yyan115.undertow, undertow-0.1.0.apk,
  sha256 bf6946ac0e80ed058749e8dbc4ddb5c95f252ed0c02b308d37e8c9a5db8dfc18
library-v3.db  database version 3, made from OpenTune 0.3.0 (also shipped in 0.4.0)
  opentune-0.3.0.apk, sha256 ca36bec0f48c1d34ec28421b465fc64afd0b68e71470ae4e52ac76791ae06e45
library-v4.db  database version 4, made from OpenTune 0.5.0
  opentune-0.5.0.apk, sha256 669f761b447c9650a402e89a50e7e3a5e5c0dc17f85032a3a9cefe5154e84a16
library-v5.db  database version 5, made from OpenTune 0.6.0
  opentune-0.6.0.apk, sha256 2e07719b14cd426ac8d6536cbcd0e4d94204c1bd5e3c2665c20f277a786eec7f
library-v6.db  database version 6, made from OpenTune 0.6.1 (also shipped in 0.6.2 to 0.6.4)
  opentune-0.6.1.apk, sha256 fa507314ab1f54a49635851112ccf9a2f3c807a3df433482950bf20f865ed6f5
library-v7.db  database version 7, made from OpenTune 0.7.0 (also shipped in 0.8.0 to 0.8.4)
  opentune-0.7.0.apk, sha256 4a5b0e4e63a79fcfabfe3b003a218eb0ef3fee5913feec2fe8b582de75eecc13
library-v8.db  database version 8, made from OpenTune 0.8.5
  opentune-0.8.5.apk, sha256 af6dd22ba778d275c8cca824e13b1d36c2bb7f257751def0c72c248b8632e37c
All files were made on 2026-12-21 on an Android 16 emulator. Each app file comes from the release
page of the project, and the checksum is the one of the file SHA256SUMS of that release.

The library in every file

- Three songs added by hand: Upgrade One, Upgrade Two and Upgrade Three, from the folder
  Music/UpgradeFixtures.
- From version 4 on, the folder Music/UpgradeFolder, scanned, with the songs Folder One and Folder
  Two.
- The local playlist Upgrade list with Upgrade One and Upgrade Three, in this order.
- Upgrade Two saved (marked as a favorite).
- Upgrade One played to the end of its 60 seconds, which counts as one play from version 3 on.
- Nothing from TIDAL: no account, no cached lists, no queued favorites or scrobbles, no downloads.
- The settings of the app live in SharedPreferences and not in this database, so no file holds any.

All songs are tone files of 60 seconds that scripts/upgrade_database.sh makes. Only their titles
are in the database, never the audio.

How a file is made

1. Start an Android emulator with a root shell and no TIDAL account. The files above were made on
   Android 16. Nothing else may use the emulator.
2. scripts/upgrade_database.sh songs
3. scripts/upgrade_database.sh install TAG    (a tag such as v0.8.5, or the path of an app file)
4. In the app, continue without TIDAL when the app asks to sign in. Close the dialog about an
   update with Later. The buttons are named Import audio (0.1.0), Import audio files (0.3.0) and
   Add files (0.5.0 and later).
   a. Add the three files of Music/UpgradeFixtures with the file picker.
   b. Create the playlist Upgrade list: New playlist, or, in the first releases, Add to playlist on
      a song and then New playlist. Add Upgrade One first and Upgrade Three second with the menu of
      the song, Add to playlist.
   c. Save Upgrade Two with the menu of the song, Save track.
   d. From version 4 on: Add folder, pick Music/UpgradeFolder and allow access.
   e. Play Upgrade One for the full 60 seconds. A listen counts after 30 seconds, and a play is
      stored when the song ends.
5. scripts/upgrade_database.sh pull PACKAGE VERSION    (PACKAGE is io.github.yyan115.opentune, and
   io.github.yyan115.undertow for 0.1.0)
   The script writes the file, checks the version, the integrity and that only the made-up songs
   are in it, and removes the app from the device.
6. Add the file to the list above, with the release, the app file and its checksum.

A release that changes the database version adds its file in the same change, made from its
release app file or from its preview app file before the release is cut.
