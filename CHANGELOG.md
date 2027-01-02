# Changelog

All notable changes to OpenTune are listed here. The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and the project uses [Semantic Versioning](https://semver.org/).

## [Unreleased]

### Added

- Download button on mix and radio pages
- Artist name in the download queue

### Changed

- Round loading indicator on every page
- Same search field on every page
- Shorter messages when TIDAL refuses a song
- Picture in picture icon on the video button
- Next try of a song or download at the time that a busy TIDAL names
- Failed download keeping its place in the queue when it is tried again

### Fixed

- Sound playing while paused after a change between 16-bit and 24-bit songs
- Fade-in at the start of a song on Bit-perfect USB output
- Song saved after its download was cancelled at the last moment
- Slow removal of a folder with thousands of songs
- Crash on Check in the scrobbling settings
- Artist added twice after two quick taps on Follow
- Crash when the library cannot be changed, for example with full storage
- Backup holding only the newest 5,000 plays
- Songs shown as downloaded after restoring a backup
- Scrobbling server taken from a backup without a check
- Crash when restoring from a very large file
- Play count of the last song lost when playback stops
- Crash when a car or headset picks a song and its list cannot be read
- Player freezing while the library is busy with a long write
- Audio details showing reduced for a 16-bit WAV file after a 24-bit song
- Cut song file left in a picked folder after an interrupted download
- Downloads still waiting after sign-out
- Every waiting download failing when the storage is full
- 24-bit output staying off for good on a phone that failed its check once
- Selected option not announced by screen readers in dialogs and menus with a choice
- Song title in the debug log for a damaged library entry
- Autoplay and the saved queue not working when playback starts from a headset, a car or the widget
- Cancel in the download notification answering late on Android 13 and earlier
- 24-bit songs sent as 16-bit on Bit-perfect USB output on some phones
- Download failing when it was interrupted at its last byte
- Song file cut when the song changed on the server during a pause of the download
- Crash on an answer with thousands of nested brackets
- Loud, distorted and fast sound after a seek on some phones
- Name of a downloaded file cut inside an emoji
- Song shown as downloaded without its file after the storage ran full
- Downloaded song listed twice after the app was stopped while saving it
- Parts of a cancelled download left on the device after the app was stopped
- Screen reader reading a changing position text over a playing video
- Memory growing with every song that played in a queue
- Saved songs not loading when a date in an answer of TIDAL is out of range
- Songs not sent through Bit-perfect USB output in rare cases
- 32-bit songs sent as 24-bit on Bit-perfect USB output
- Music videos not sent through Bit-perfect USB output
- Loading indicator at the top of a page that is still empty
- Message that nothing is there while a search or a folder loads
- Buttons under the system buttons and cut navigation labels with the phone on its side
- Play on a headset or the widget doing nothing or needing two presses
- Crash after a press of Play on a headset with no saved queue
- Library showing 0 tracks while it loads
- Library and playlist folders shown as empty when they could not load
- On device page and download queue shown as empty when the app starts
- Playlist on the device showing 0 tracks while it loads
- Playlist shown as empty after a failed load or in offline mode
- Add songs shown as empty while it loads or after a failed search
- No folders yet shown while the playlist folders load
- Mix without songs showing an empty page
- No results shown in offline mode for albums, artists and playlists
- File of a folder shown as added individually while its details load
- 0 minutes shown for a moment on a running sleep timer
- Action sent to the wrong TIDAL account after a quick sign-out and in
- Home of the previous TIDAL account shown to the next one
- Home loading without end after a sign-out while it loads
- Searches of the previous TIDAL account shown to the next one
- Failed downloads of the previous TIDAL account kept for the next
- Library folder of the previous TIDAL account open for the next one
- Queue of the previous TIDAL account still there after a sign-out
- Songs saved by the previous TIDAL account shown as saved for the next
- Plays sent to the ListenBrainz account of the previous listener
- 64-bit floating-point files played with 16 bits
- Visualizer standing still for 8-bit and 64-bit files
- Playback speed or player volume changed by another app
- Bit-perfect USB output skipped when Android does not report the DAC
- Debug log saying that sound starts while the output is refused
- Bit-perfect USB output skipped after a switch from Bluetooth
- Bit-perfect USB output skipped after another app used the DAC
- Slow changes of an open play queue with thousands of songs
- Slow start of a play queue with thousands of songs
- Whole play queue written to the storage again every ten seconds during playback
- Freeze when AI content is switched off with thousands of songs in the play queue
- Avoid repeats list jumping back when the keyboard closes
- Replaced song file on the device playing its old content
- Search text jumping back to an earlier one while typing
- Song file left in the download folder by a stopped download
- Song file left in the download folder after the app was stopped
- Song downloaded again after the app was stopped while saving it
- Old copy of a download left after the app was stopped while moving it
- Part of a long list waiting without end in the download queue
- Playback stopping before a song that is late or cannot be played
- Download stopped and started again when another song was added at its start
- Wrong message when the connection broke during sign-in or renewal of the session
- Message to sign in again and failed downloads during a short outage of TIDAL
- Message about an unreadable account when the connection broke at the end of sign-in
- Login page of a network saved as a song
- Endless wait for a very slow answer of TIDAL
- Empty line in the debug log at which TalkBack stopped
- Download failing for good after the app was stopped while saving the part of a song
- Song skipped after a short failure of the decoder or sound output
- Music staying silent after a short failure while the screen is off
- Music starting by itself after Stop when the connection returns or a USB DAC is connected
- Autoplay starting late while the screen is off
- Autoplay starting the music again after a pause at the end of the queue
- Sleep timer not stopping the music at the end of the last song
- Song file ending at once without a message when it cannot be played
- Playback stopping at a song file that cannot be read
- Some M4A files with uncompressed audio of more than 16 bits not playing
- Noise when playing some M4A files with uncompressed 8-bit audio
- Wrong format or length shown for some song files
- Playlist or folder created more than once when the connection broke
- Endless wait for a very slow answer of the scrobbling server
- Library not showing a change that TIDAL made before the connection broke
- Plays of a backup left out without a message when the storage is full
- Downloads on a memory card lost from the library when the card was away
- Downloads set to Wi-Fi only going on over mobile data
- Waiting downloads failing one after another while there is no network
- Every waiting download failing when the TIDAL session has ended
- Waiting downloads failing one after another during an outage of TIDAL
- Songs fetched from TIDAL and thrown away while the download folder is missing
- Waiting downloads standing still after the storage was full
- App closing at every start after one entry of the download queue was damaged
- Song that can never be downloaded after the phone lost its power at the start of its download
- Download failing too early when it was cancelled after some tries and queued again
- Playlist opening behind the page that it was tapped on
- Playlist opening again after it was left, or the next page closing, when saving a change to it took long
- Another song playing after a tap on the top search result
- Screen turning off in the middle of a music video
- Page of a TIDAL link or a notification hidden behind a music video, a menu or a dialog
- Player, menu or Settings closed by a TIDAL link that cannot be opened
- Full player that Back and its button could not close after a swipe up while it closed
- Half-typed name lost when a TIDAL link was opened
- Music video starting over after a change to dark mode or of the text size
- Music video starting to play with the screen off
- Play button of a music video doing nothing after its end
- Play button of a music video doing nothing after the video failed
- Controls of a music video disappearing while a screen reader is on
- Error message of a music video hidden behind the play button
- Loading indicator of a music video hidden behind the play button
- Music breaking off when shuffle is switched on or off in a play queue with thousands of songs
- Music breaking off when AI content is switched off with thousands of songs in the play queue
- Music video stopping on its way into the picture-in-picture window on Android 17
- Newest lines of the debug log moving off the screen when song names are included
- Queue of a TIDAL account back after the app was closed during the sign-out
- Data of a TIDAL account left when the app ended during the sign-out
- App closing at the start when the library cannot be read
- Data of a TIDAL account left after a sign-out with a full storage
- Searches, queue and ListenBrainz uploads of a TIDAL account passed on to the next one after a sign-out in 0.8.5
- Action sent to the wrong TIDAL account when another one signs in without a sign-out
- Song of a TIDAL account put into the queue by a car during the sign-out
- Cover of an earlier song staying on the widget
- Library folder of the previous TIDAL account open after a change of theme or text size
- Parts of file names in the debug log
- Number of a mix, artist or album in the debug log
- Name of an own scrobbling server in the debug log
- Covers requested from TIDAL in offline mode
- Waiting plays still sent after scrobbling was turned off
- Scrobbling token sent to the previous server when server and token are changed together
- Library change missing in a car and in offline mode after a restart
- Settings for Volume normalization and Allow AI content missing after a sign-out while downloads remain
- Two playlists of one name joined into one by a restore
- Crash at every start after restoring a backup with a very long text
- Backup blamed when a restore fails with full storage
- Covers loaded from other servers after restoring a backup
- Own audio files missing from playlists and history after a restore
- Saved own audio files missing after a restore
- Seek bar without effect in songs downloaded in AAC
- End of a song cut off when the phone returns no sound for the next one
- No message for a FLAC song without sound when another song follows it
- 24-bit output switched off by a damaged or unreadable FLAC file
- Silence and a pause at a song file that is damaged after its start
- Downloads lost after removing a music folder that is also the download folder
- Access to older files and folders lost after adding many files
- Removed download back, or a newer one lost, after a song of the queue played
- Library blocked after a scan that found thousands of songs gone
- Waiting ListenBrainz listens deleted by a wrong server address or a login page
- Scrobbling shown as on after a restore on a phone without the ListenBrainz token
- ListenBrainz token kept for the server of a restored backup while the phone could not read it
- App closing on Check token when the pasted token holds a special character
- ListenBrainz server without https saved although the app cannot reach it
- Sign-in failing when Offline mode was on while no account was connected
- Hearts given while signed out undone at the next sign-in
- Request that ran out of its time missing in the debug log
- App closing after Cancel in the download notification with full storage
- Songs left in the library after a folder was removed during its first scan
- Music stopping at songs of a removed folder that stayed in the queue
- Downloads by artists such as .38 Special hidden in a chosen folder
- Noise when playing M4A files with uncompressed audio without a sign
- Songs lost from playlists after a folder inside a music folder was renamed or moved
- File picked from the Audio list listed a second time
- Play queue emptied by a spoken request in a car that finds no song
- Changed or half-written covers of own files staying wrong
- Playlists, saved songs and plays lost when a renamed folder is picked again
- Single files over the limit of Android left out without a word, or with a wrong reason
- Song not counted when it is played again after the queue ended
- Music starting over another app after a lost connection
- Silence after Next when the connection was lost
- Pause not working while a song loads
- Message about the connection while the sound output is tried again
- List picked in a car playing in order with shuffle on
- Album left in a mixed order after shuffle is turned off
- Saved play queue shuffled again at every start with Avoid repeats on
- Song added by hand moving to the end when shuffle is turned off
- Shuffle turned off after a restart changing nothing
- Songs that are not downloaded offered to a car and a voice search in offline mode
- Downloaded playlists shown as empty in a car in offline mode
- Shuffle starting with a song that played lately with Avoid repeats on
- Another song removed, moved or played when the queue was touched right after Shuffle
- App closing at a scan or a download when the library is unreadable
- Playlist left with a part of its songs when the storage is full
- Whole list lost when TIDAL sends one song without a number
- App closing when TIDAL sends an entry twice in a search or the credits
- Stored song lists of opened playlists growing without a limit
- Memory of opened pages growing without a limit
- Equalizer unavailable while another app uses it for all sound
- Buttons under the camera at the top when the status bar ends above it
- Changes to a playlist or to the files of the phone shown seconds late
- Streamed songs not playing when the storage of the phone is full
- Songs prepared on Wi-Fi loading in the Wi-Fi quality on mobile data
- Wi-Fi audio quality used on a phone hotspot, and mobile quality on a network cable
- Playback waiting and stopping at a protected or damaged song in place of skipping it
- Audio details saying Bit-perfect after the sound moved from the USB DAC to Bluetooth
- Song stopped as unavailable on Bit-perfect USB output when Android gave no list of formats
- Gap or stop on Bit-perfect USB output after one missing answer of Android
- Song played with fewer bits on Bit-perfect USB output after a move of the position
- Song losing Bit-perfect USB output when a paused music video is moved
- FLAC files with very short blocks never starting
- Fade-in at the start of some MP3 and AAC songs on Bit-perfect USB output
- Battery used by the visualizer while its bars are not on the screen
- Full Wi-Fi power held while songs on the phone play
- Spoken request starting again after a change of the theme or from recent apps
- Message about an expired sign-in on every return from recent apps
- Crash when another app opens OpenTune with data that cannot be read
- Failed sign-in on the first screen without a message
- Messages hidden behind the full player and behind sheets
- Playlist jumping back to the top after a song was moved, removed or added
- Playlist opened in offline mode staying short after offline mode is off
- Long swipe on the top search result queuing the song of an earlier search
- Songs in a long play queue that cannot be dragged far
- Swipe to the previous song starting the current song again
- Queue emptied without a question by a screen reader on the small player
- Names with accents and searches that end in a space not found on the phone
- Search waiting for the answer to the search before it
- Settings showing Connected to TIDAL after TIDAL ended the session
- Typed text and open dialogs lost when the theme changes or Android ends the app
- TIDAL link lost when the screen is built again before the first sign-in ends
- Library deleted without a message when its file is damaged
- Screen freezing for a moment when a long queue is emptied while it is saved
- First press of Play after a finished queue staying silent
- Saved queue lost after a sign-out in the moment in which the app was opened
- First of two songs lost when they were added while a long list was prepared
- Widget showing play while a song loads, although the press paused it
- Widget showing pause after the app was ended while it played
- Last cover staying on the widget beside "Nothing playing"
- Cover of every song loaded for the widget while no widget was on the home screen
- Full player opening by itself after the queue was cleared
- Queue shown as empty for a moment after Android had ended the app
- Seek bar showing the old place for a moment after a seek or a change of song
- List named as the source of songs that were added to the queue later
- Title of a played song weaker than its artist in the queue
- Sleep timer showing 0 minutes and stopping the music much later after the phone had slept
- Memory of the player kept after playback had ended
- Credits of one song shown under another after a slow answer
- Rows added with Load more lost after coming back to a page
- Pull down in a playlist folder not refreshing it
- Playlist changed elsewhere staying out of date after a refused edit
- No message when a refresh or Load more fails
- Retry offered in offline mode where it cannot help
- Error card staying after the connection returns
- Whole library loaded again at every change of network
- Library read again and again while the app is in the background
- Saved album or followed artist gone for a minute when saved while the library loaded
- Changes made after reopening the app loading the whole library
- Follow and Save shown as not set while the library loads
- Read more missing on some artist and album texts
- Results of an earlier search left under new words after a failed search
- Artists and playlists sorted again at every step of a download
- No message when the debug log cannot be saved
- Removing a saved song without a connection saying that it was saved
- Android settings opening after notifications were refused twice
- Download button counting songs that are already on the device
- Part of a long list played or downloaded without a word when the rest of it was not loaded
- Download of a long list lost when its page was scrolled or left while it loaded
- Play and Shuffle of a long album lost when its page was left while it loaded
- Wrong order of downloads under Recently added
- Format missing for a download that TIDAL sends as one file
- Cover of an older download fetched over mobile data with downloads set to Wi-Fi only
- Downloads in High and Low quality without title, artist, album and cover
- Player saying Downloading for a song that waits for Wi-Fi or for its turn
- Saved queue with a song twice reported with more tracks than its playlist holds
- Lyrics, music folders, pages and crash reports held back after the phone clock had been ahead
- Downloads marked as failed when the library has no room left
- Old download that could not be removed from the device
- Music chosen later replaced by a radio, a mix or a list that arrived late
- Music starting after a pause when a radio or a list arrived late
- Download going on over mobile data after the switch to Wi-Fi only
- Playback interrupted or paused after moves of the position to places close by
- First press of Play staying silent after an update when the queue had finished
- Queue called empty and player closed by an event while the queue was brought back
- Step on the queue lost or taken on another song after two taps on Shuffle
- Notification offering Play while another app speaks, although its button paused
- Seek bar doing nothing after the song that played was removed from the end of the queue
- Songs added late to a playlist of the phone while TIDAL is slow to answer
- Change of a saved song lost while an earlier one was on its way to TIDAL
- Saved songs missing after their list changed on TIDAL while it loaded
- Songs missing from an open playlist of the phone after a backup is restored
- Music video without buttons after the screen turned on the way to the small window
- Wrong song moved in the queue when a car or watch changed it during a drag
- Counts read wrong on phones in other languages
- Libraries and a list missing from the licences
- Choices of dialogs and the sleep timer out of reach on a low screen
- Words cut or broken on small phones and with large text
- Buttons and centred lines that do not line up with large text
- Disabled button brighter than a working one in the Obsidian theme
- Sliders without a name for a screen reader
- Flat twice in the equalizer list
- Lyrics asking for a connection after a sign-out
- From the album above a song without an album
- Credits asking to try again without a Retry button
- Home not saying that a part of it failed to load
- Android 11 freeze logged without what the app was doing
- No-results icon drawn without the top of its circle
- Song removed from the queue, or track changed, by the back gesture
- Black screen on Android 14 and 15 after reopening the app while a video moves into the small window
- Skipped songs and a paused queue shown as playing now on ListenBrainz
- Error message of a music video over its title on a small phone on its side
- Numbers and full stops at the wrong end of a line on right-to-left phones
- Black screen on Android 16 after reopening the app while a video moves into the small window

## [0.8.5] - 2026-12-20

### Added

- Message when the USB DAC has no bit-perfect format for a song

### Changed

- Track number beside the cover in playlist and mix rows

### Fixed

- Crash with thousands of songs in the download queue
- Songs playing through the Android mixer while Bit-perfect USB output is on
- Scrollbar missing on mixes and artist radios opened from Home
- Main screen showing before the full player after a tap on the player notification
- Text cursor handle of the search field staying on top of a playing video
- Crash while playing a damaged song file on Android 17
- End of a song cut off when the next one has a different bit depth
- Playback stopping by itself just after it starts on Android 13 and 14
- Crash when shuffle is turned off during a song from the end of an album or playlist
- Crash at the start of the app with thousands of saved tracks
- Screen freezing with thousands of songs in the play queue
- Crash with a song title that ends in half an emoji
- Parts of a damaged backup restored before the error message
- Last song hidden with the scrollbar at the end of a long list
- Message under the custom time of Avoid repeats hidden by the keyboard on a small screen

## [0.8.4] - 2026-12-15

### Added

- Scrollbar on long lists
- Artist names under each mix
- Message when a USB DAC stops responding in bit-perfect mode

### Changed

- Song covers in playlist rows
- All mixes from TIDAL under My Mixes
- Player notification opens the full player while a song is loaded
- More detail and millisecond times in the debug log

### Fixed

- Android Auto playing only the selected song of a playlist or Tracks
- Short pause in playback when Bit-perfect USB output is turned on or off without a USB DAC
- Interrupted downloads starting over from the beginning
- Cover and audio format missing in the player after unlocking the phone
- Continue listening cover filling the screen on tablets and foldables
- Home opening below its top, past the Continue listening card or its first rows
- Buttons spanning the whole screen on tablets
- Playback stopping at a song that cannot play after earlier songs failed
- Keyboard covering the custom time of Avoid repeats on a small screen
- Album sort under On device mixing discs and albums with the same name
- Folder scan skipped when requested as another scan ends

## [0.8.3] - 2026-12-13

### Added

- Open tidal.com links in OpenTune
- Permissions page in Settings
- Debug log in Settings: a timeline of what the app did, to save or share
- Decoder, output and device in Audio details
- AI tag in the mini player
- Explicit tag on albums
- Tap on the notification of a download to open the download queue

### Changed

- Equalizer and volume normalization turned off while bit-perfect USB output is on
- Explicit and AI tags before the title of a track or an album
- Appearance section of Settings renamed to General
- Check for updates moved from About to General

### Fixed

- Media controls from a watch app such as Gadgetbridge ignored
- Voice request to play music ignored when it opens OpenTune
- Downloads failing after a dropped connection, such as Wi-Fi turned off and on
- Full storage reported as a lost connection when a download fails
- 24-bit songs reduced to 16-bit while bit-perfect USB output is on
- Bit-perfect setting left in Android after OpenTune closes
- Bit-perfect output set to the wrong sample rate or bit depth
- Playback freezing with no message when the audio output stops responding
- Too much space above the number of tracks in the Library and under On device

## [0.8.2] - 2026-12-03

### Added

- AI tag on tracks and albums that TIDAL marks as AI-generated
- Allow AI content setting, under TIDAL: while it is off, tagged tracks are greyed out and skipped
- Download button beside the title of the saved tracks

### Changed

- Shared track links open a page where the receiver chooses a streaming service
- Shuffle of the saved tracks and of the tracks on the device as an icon beside their title
- Sort button of the Library and of the tracks on the device in line with the menu buttons of the rows
- Section names on artist pages: Albums and Similar artists
- Theme picker as a page of Settings
- Pull to refresh in the Library
- Library changes made on other devices show within about a minute
- Backup, restore and download folder pickers start at the top of the storage
- Text of the Connect TIDAL card
- Saved tracks tab of the Library renamed to Tracks

### Removed

- Credits section of artist pages
- Close button of the track menu and Done button of the Add songs sheet

### Fixed

- Repeated tracks in the Library when the list changed on another device while it loaded
- Period names cut off on the listening statistics page at large text sizes
- Downloaded songs listed twice when their file is added by hand or found in a folder
- Title of the listening statistics and download queue pages sitting lower than on other pages
- Labels cut off in the theme samples on phones with three navigation buttons
- Download queue listed twice on On device while one download runs and another has failed
- Back button of the download queue page sitting further right than on other pages
- Player naming the album as the source after Shuffle of the saved tracks

## [0.8.1] - 2026-11-24

### Changed

- 24-bit songs are checked before they play, and a phone that cannot play them correctly uses 16-bit and says so in the audio details

### Fixed

- Songs playing extremely loud, distorted and fast on some phones
- Songs that TIDAL offers only in lower quality not playing while Lossless is selected
- Mixes showing only the first 5 songs

## [0.8.0] - 2026-11-23

Please note that the minimum supported Android version has been bumped from Android 8 to Android 10.

### Added

- Drag gesture to open and close the full player
- Swipe on a track to play it next or add it to the queue
- Custom time for Avoid repeats, from 1 minute to 365 days, entered as days, hours and minutes
- Download folder setting with the system folder picker, applied to new downloads
- Card for the download that runs, in the list of what is on the device
- Location of a downloaded track in its details
- "End of queue" and "Start of queue" messages when a swipe has no track to go to
- "No connection" message in the small and the full player when a lost connection stops playback
- Description of the Experimental section
- Tabs for tracks and artists in Listening statistics, with every track and artist of the period
- Confirmation before the download folder changes
- Confirmation before playback stops and the queue is cleared
- Cancel all in the download queue, with a confirmation
- Confirmation before a page downloads more than ten songs
- Date and time of when a track was added, in its audio details

### Changed

- OpenTune needs Android 10 or later, so that it saves downloads without any storage permission
- Swipe on the small player or the cover changes the track
- Stop playback moved to the end of the menu of the full player
- Small player without a Next button
- Title, tools and Shuffled state of the queue stay at the top while the rows scroll
- The full player opens the queue from its bottom row only, and the card of the next track shows what plays next
- Downloads run one at a time, in the order of queuing
- Permissions page comes once, after the first sign-in, with the download folder and the optional notifications
- Download folder is a plain row in Settings that shows the folder, and the folder is chosen after a confirmation
- Small player is hidden in Settings
- Audio details name the source as TIDAL, Downloaded or Local file, and a downloaded track keeps its quality label
- Messages of Avoid repeats show only when the time is wrong
- Credits text is larger, with more room under its header
- Download button of a playlist is on the page while the songs load
- Arrow only on the actions that open a page
- Permissions page says Required and Optional
- Pop-up of the download folder describes the change, and a change on the permissions page is not announced
- Navigation bar behind the three buttons is transparent
- Larger title in pop-ups, and an outline on the second action
- "Filter" renamed to "Search" in the library
- Inactive lyric lines are easier to read
- Tracks added to the queue play before the rest of the album or playlist
- One dialog style that follows the theme
- Download queue on its own page, opened from On device
- Update check ignores test versions such as 0.7.1-rc1
- Clear message when TIDAL stops accepting the app, without signing out
- Avoid repeats moved to Experimental and Listening statistics moved to Data
- Full-screen spinner while the sign-in finishes
- Version in About marked as prerelease below 1.0.0
- Equalizer preset list shows part of the fifth entry
- Visualizer redesigned with bars that grow from the middle and peak markers

### Fixed

- Audio details and the track menu of the player showing a download as not finished
- Equalizer and scrobbling switches having no name for a screen reader
- Cover of Continue listening having no name for a screen reader
- Play and Pause button of the small player having no name for a screen reader while a song loads
- Equalizer menu jumping from the top to the bottom of the field when it opens for the first time
- Dot at the end of the progress bar of a download
- Cross of a swiped queue row missing when the row moves to the left
- Gap between the periods and the list in Listening statistics
- Scroll position, tabs and typed text being lost when a screen opens over another one, for example Settings over an artist page
- Sign-in text and the page header being unreadable on dark themes
- Credits sheet changing its height
- Seek bar dot sitting above its line
- "Shuffled" in the queue looking like a button
- Lists jumping back to the top after returning from an album, artist or playlist
- Downloads waiting for Wi-Fi not starting after Download over mobile data is turned on
- Clear failed downloads showing when no download has failed
- Visualizer showing the lowest bars at the same height and the treble too low
- Wrong track being removed from the queue after another track was removed
- Library sync stopping after TIDAL refused a saved track
- Playback retrying every 2 seconds without end after a failure
- Waiting ListenBrainz listens being dropped on a rate limit
- Sign-in being lost after a temporary keystore error
- Backup missing the Autoplay, Avoid repeats, Visualizer, update check and custom equalizer settings
- 24-bit tracks being played as 16-bit
- Downloads failing when they start while the app is in the background on Android 12 and later
- Video sound playing on after the picture-in-picture window is closed
- Download all starting every download at once
- Queue stopping at a track that cannot play
- Queue and position being lost after the app is swiped away
- Stutter with queues of thousands of tracks
- Covers of local files taking more storage than needed
- Soft cover picture in the full player
- Queue not being shuffled after playing a list while shuffle is on
- Saved tracks list ending before the last track
- Saved tracks not following the order of the account
- Tracks removed from the saved tracks in another app still shown as saved
- Home jumping when returning to it from a page

## [0.7.0] - 2026-11-08

### Added

- A finished download is one tagged audio file in the Music/OpenTune folder, with title, artist, album, track number and cover, and any file manager or music player can open it. Settings shows the folder.
- A page after the first screen asks for the permissions that the version of Android needs: notifications on Android 13 and later, and storage on Android 9 and older.

### Changed

- Downloads from earlier versions move into the folder once, in the background. A download that cannot move keeps playing as before.
- A download whose file was removed elsewhere is a stream again.
- A folder scan leaves the files of downloads out, so a track does not appear twice.

### Removed

- Export audio file, because the download is the file.

## [0.6.4] - 2026-11-07

### Changed

- OpenTune is licensed under Apache-2.0 and no longer under GPL-3.0-or-later. Releases up to 0.6.3 stay under the GPL for those who have them.
- Signing in opens the browser at once, without a sheet in between. A bar shows while the app completes the sign-in, and a failure appears as a message.
- The first screen reads "Unofficial open source music player for TIDAL with local playback", and its note puts each sentence on its own line.
- The card and the account row read "Sign in to stream, download and manage your TIDAL library". Privacy reads "No ads, analytics or tracking. Streaming is provided by TIDAL."
- The version row has the title Version and the number below it.
- A line of text that holds one sentence has no full stop. Text with several sentences keeps its full stops.
- The empty list of On device sits in the middle of the free space.

## [0.6.3] - 2026-11-07

### Changed

- The card and the account row read "Connect TIDAL" with "Sign in to use TIDAL features and settings."
- Light comes before Dark in the theme picker.
- The equalizer has a Custom entry that keeps the bands that you set. Its preset field is inactive while the equalizer is off, and its list shows four entries at a time and opens below the field.
- The information button of the listening statistics sits on the line of the title, and a change of period no longer flashes a loading indicator.
- About starts with Check for updates, and the version has no description. The title of an empty list is centred.

## [0.6.2] - 2026-11-07

### Added

- Check for updates, under About, looks for a newer release when the app opens and shows a dialog when there is one. A switch turns it off.
- The theme picker shows the swiped theme in the whole app at once. Use keeps it, and closing the picker brings back the saved theme.
- Listening statistics has an information button that explains when a track counts as played.

### Changed

- Licenses lists OpenTune and each component with its licence, and a row opens the licence text. The notices carry no other text.
- The first screen, the sign-in sheet, the empty list of On device, the account row, the About text and the explanations of Avoid repeats and Clear listening history have new wording. The sign-in sheet no longer carries the password sentence.
- Avoid repeats names its list Avoided tracks, and the action on a track is Allow.
- The text of the statistics states the real rule: a track counts after half its length or 4 minutes, whichever comes first, and never before 30 seconds. The selected period is a filled segment.
- Add files and Add folder fit narrow screens.

## [0.6.1] - 2026-11-07

### Added

- Avoid repeats has its own page. It lists the excluded tracks with the time of their last play and the time that remains, and Include lets a track play again at once.
- Experimental has two download options. Download saved tracks downloads a track when it is saved with the heart button. Download played tracks downloads each track that counts as played and asks for confirmation. Turning one on turns the other off.
- Listening statistics has its own page, and the period is chosen with a segmented button.
- The equalizer chooses its preset from a list that shows the current preset.

### Changed

- Without an account, On device is the only place, with its text filter and no navigation bar. Settings that only apply to TIDAL appear once an account is connected.
- Experimental is a section of the Settings list and no longer a collapsed row.
- The licences open as a list with one page for each document, in place of a dialog with seven tabs.
- New installs follow the theme of the device. Audiophile Gold is named Gold, and the themes no longer carry descriptions.
- The About section names OpenTune as an unofficial open source Android music player for TIDAL, for every version.
- Offline mode is switched off when the account is disconnected.

### Removed

- Keep saved tracks offline, which became Download saved tracks. A saved track is downloaded when it is saved, and tracks that were saved earlier are no longer downloaded in the background.
- The Audio output list, which only repeated what Android reports.

## [0.6.0] - 2026-11-07

### Added

- Local files are known by their document, so a file that you add by hand and that a folder holds is one track. A file is read again when it changes.
- Local files show their bit depth, sample rate and bitrate, carry a Local mark and have a details sheet with their location, folder and size. A file without a picture takes the cover of its folder, or a coloured tile with a note.
- On device sorts by date added, title, artist or album, and filters by text. Downloads and Local files have their own filters.
- The queue shows artwork, reorders by dragging a row and removes a track with a swipe. A swipe on the mini player stops playback.
- Playlists of the account and playlists made on the device share one list in Library. A playlist page has Add songs, which searches TIDAL and the local files and adds tracks without leaving the page. A new playlist is created on the account or on the device.
- Avoid repeats puts recently played tracks last in shuffle and leaves them out of radio and autoplay.
- A visualizer shows the spectrum of the music over the artwork in the player, on Android 11 and later.
- Download over mobile data, with a confirmation before it turns on.
- A download notification shows its progress and has a Cancel button.

### Changed

- Shuffle reorders the queue itself. The queue shows what plays next, and play next and reordering work while shuffle is on. Turning shuffle off restores the earlier order.
- Settings put the equalizer, ListenBrainz, the visualizer and bit-perfect USB output under Experimental, which is hidden until opened. Switches respond to a tap anywhere on their row. The wording of the settings is shorter.
- The theme picker fits on one screen, and the licence texts open in a dialog with one row of tabs.
- Biographies keep their paragraphs.
- A local file that cannot be read gives a clear message, and a folder scan that fails keeps what it found before.
- Track radio is named Play similar music.
- The Settings icon is a gear. Opening an album or an artist from the player works when Settings is open behind it.
- Downloads use the mobile data setting in place of Wi-Fi only.

### Fixed

- A folder on a memory card that was not available at the time of a scan no longer empties the library of its files.
- The licence texts open without a delay.

## [0.5.0] - 2026-11-02

### Added

- A welcome screen on the first launch. Sign in to TIDAL, or use local music only. Without an account the app offers On device and Search.
- On device replaces Downloads. It holds the tracks downloaded from TIDAL, audio files, folders and playlists made on the device, with filters for each.
- Folders on the device. Add a folder with the system folder picker and OpenTune scans it, reads its subfolders and keeps it up to date.
- Twelve themes: Dark, Light, Obsidian, Audiophile Gold, Cyberpunk, Neon, Ocean, Ember, Forest, Paper, Sky and Rose, and a choice that follows the device. Each has its own colours, corner shapes and type. The theme picker previews each theme with the real interface.
- The player title opens the album, and the artist name opens the artist page.
- Autoplay keeps similar music playing when the queue ends. It is on by default and can be turned off under Settings.
- Save playlists from other people, such as editorial playlists, from the playlist page.
- Space Grotesk and JetBrains Mono join the bundled fonts, with their licences.

### Changed

- The player keeps its controls at the bottom of the screen on every screen height and display size. The actions below the transport controls are equal columns with captions, so longer translations shorten a caption and never move a button.
- Playback buffers up to 90 seconds ahead. Lossless tracks used to run down to an empty buffer between loads, which paused the music after a short hiccup. A silent connection now fails after 12 seconds, loads retry for longer, and playback resumes by itself when the network returns.
- Covers that fail to load are requested again after a pause and when the network returns.
- Only the progress views redraw while a track plays. The rest of the screen no longer updates twice a second, which keeps scrolling and navigation smooth during playback.
- Settings are grouped into Account, Playback, Offline and downloads, Appearance, Listening, Data and Advanced. Bit-perfect USB output moved to Advanced. Scrobbling is named ListenBrainz.
- The wording of settings, messages and errors is revised.
- Home replaces Listen in the navigation.
- The theme setting is a single choice. Existing settings and backups map to the closest theme.

## [0.4.0] - 2026-11-01

### Added

- Playlist folders: Library shows your TIDAL folders and the playlists inside them. Create, rename and delete folders, and move a playlist into a folder with its folder button. Deleting a folder moves its playlists to the top level first.
- Translation support. All text in the interface, the widget, the notifications and the error messages comes from string resources, and the system language settings list every language that has translations. [docs/translating.md](docs/translating.md) explains how to add a language. Only English ships so far.
- TIDAL pages, such as Home and Explore, now ask TIDAL for text in the language of the device.
- Checks for translation: a script rejects text that is written in code, and a device test runs the main screens in a pseudo-language to show that no text is left untranslated.

### Changed

- The ATMOS badge is gone. TIDAL sends this client the stereo mix of every track that also has an Atmos mix, so OpenTune cannot play Atmos. The limit is listed in the usage guide.

### Fixed

- Missing fields from TIDAL no longer appear as the word "null" in lists.
- The button row at the bottom of the player wraps onto a second line when the labels do not fit, instead of squeezing them. This affects small screens and longer text.

## [0.3.0] - 2026-11-01

OpenTune now has its own application ID, `io.github.yyan115.opentune`. It installs next to the earlier prerelease builds and does not update them. Downloads and the TIDAL session from those builds do not carry over, so export any downloads you want to keep before you uninstall.

### Added

- Synced lyrics in the player. The current line is highlighted and centred, and a tap on a line seeks to it. Lyrics are kept on the device after the first load.
- Personal sections on Listen from TIDAL: your mixes, radio stations, albums based on what you played, new releases and editors' playlists. Pull down to refresh.
- Explore in Search: genres, moods, decades and the Hi-Res page. Recent searches stay on the device.
- Search shows a top result and has tabs for tracks, albums, artists, playlists and videos.
- Artist pages with biography, popular tracks, albums, singles, playlists, videos and related artists. Follow artists and play artist radio.
- Album pages with TIDAL's review, quality badges and full credits. Mix pages for your daily mixes.
- Track radio and track credits in the track menu.
- Library lists followed artists and can filter and sort saved tracks and albums. Shuffle plays all filtered tracks.
- Sleep timer in the player: 15 to 90 minutes, or the end of the current track.
- Volume normalization from TIDAL's ReplayGain values, by track or by album. It is off by default.
- Equalizer with presets, using the equalizer that Android provides.
- Audio output information in Settings, showing where music plays and which sample rates the output accepts.
- Bit-perfect output to a USB DAC on Android 14 and later. It is off by default.
- Listening history on the device, with a statistics view for top tracks and artists.
- Optional scrobbling to ListenBrainz or a compatible server. It is off by default and queues listens while the server is out of reach.
- Music videos from artist pages and search, with picture-in-picture.
- Back up and restore for settings, device playlists and listening history.
- Keep saved tracks offline: downloads your saved TIDAL tracks in the background.
- Move tracks up and down in your playlists, on the device and in TIDAL.
- Mixes in Library, "Playing from" in the player and saving the queue as a playlist.
- Browsing for cars and Bluetooth devices, including Android Auto, and voice requests such as "play Nujabes".
- A home screen widget with the current track and playback buttons.

### Changed

- Sign in through the browser only. The device-code option, the pasted-link option and the client override setting were removed.
- OpenTune no longer appears in the Android share sheet.
- Releases are built, signed and published by a GitHub Actions workflow with a build provenance attestation. They use a new signing key, listed in the README.

## [0.2.0] - 2026-10-31

Published under the application ID `io.github.yyan115.undertow`.

### Added

- Gallery design across the whole app, with serif headings, custom icons and a floating player.
- Seven color themes, each with light, dark and system appearance.
- Source details in the player showing codec, bit depth and sample rate.

### Changed

- Renamed the app to OpenTune.

## [0.1.1] - 2026-10-30

### Added

- Browser sign-in that returns to the app automatically.

### Changed

- Lossless quality settings reject lossy responses.
- New installs default to lossless quality on Wi-Fi and mobile data.

## [0.1.0] - 2026-10-30

### Added

- TIDAL search, collection browsing and full-track lossless playback.
- Downloads that play without an account.
- Export of downloads as tagged FLAC files without re-encoding.
- Local audio import, device and TIDAL playlists, queue editing, shuffle and repeat.
- Background playback with notification, lock screen and Bluetooth controls.
