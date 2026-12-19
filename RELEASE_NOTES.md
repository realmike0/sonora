## Sonora 0.90-beta (part 6)

**Fix**
- Sonora Connect and Listen together now run in real time over a WebSocket (no more polling): commands and playback state arrive instantly
- Listen together: the host is the phone that created the room (not the account), so you can test with the same Sonora ID on two phones
- Guests follow the host: same song, same position, play/pause together; guests can no longer pick songs, pause, seek or skip
- Closing the room from the host closes it for everyone; guests see how many people are listening
- Server: needs a new deploy (Durable Object "Hub")

## Sonora 0.90-beta (part 5)

**New**
- Inbox in Settings (next to Manage): messages from the team and tickets with the admin (chat)
- When you open Sonora a banner drops from the top with a complaint, suspension or ban, with a button to open a ticket
- Full-screen notification (like the headphones one): yellow for a complaint, grey for a suspension, red for a ban. On Android 14+ allow it in Settings → Advanced
- Moderators: tagged by the admin, they can remove comments, suspend (up to 7 days), send complaints and report to the admin
- A small shield next to moderators shows how long they have been moderators (see docs/MODERATORS.md)
- Reports weigh more when they come from moderators, and the admin's report hides a comment right away
- Fix: the AI rating card (overall pie chart, per-song scores) no longer disappears after showing: it keeps the last rating, caches it in memory, and offers a retry if the request fails
- "Sync now" button in Settings → Info: favorites and playlists created in the app are the same on all your phones
- Support: Inbox -> "Support" opens an AI assistant for common questions; "Talk to a moderator" turns the chat into a ticket
- Moderators can now answer tickets from the new Staff page in Settings, which also has the moderators' group chat and a direct chat with the admin; the admin can post notices and turn the staff chat off
- Profile picture: tap the circle in Settings to change it; it is synced with your Sonora ID and shown next to your comments
- Artist community: artist page -> menu -> "Artist community" (fan discussion with the same AI and moderator checks as comments)
- Sonora Connect: control your other phones with the same Sonora ID (play/pause/previous/next, see what they play). Opt-in switch in the timer sheet -> "Sonora Connect and Listen together"
- Listen together: create a room, share the 6-letter code, everyone hears the same song at the same time (the creator controls)
- Share a song as a YouTube Music link from the song menu; open or share YouTube Music / youtu.be links into Sonora, or paste one in the search box
- Community playlists (Library): browse, play, save to your library, publish yours (checked by AI, reportable, removable by moderators)
- Notification player: Like and Shuffle buttons next to previous/play/next, and the status-bar icon is now the Sonora logo (not the play triangle)
- Sleep timer (15–90 min or end of the song) from the new timer button in the player; it works even with the app closed
- Speed and pitch sliders (0.5x–2x) in the same sheet
- Support for external equalizers like ViPER FX, Wavelet or the system equalizer: Sonora shares its audio session with them, plus an "External equalizer" button in the player and in Settings
- Fix: the Pages workflow no longer fails if site/ is missing
- New download page (realmike0.github.io/sonora) with features, F-Droid/Obtainium links; the web player moves to /sonora/web/
- Fix: crash when playing a song on Android 12 and older (Android 10 included)
- If Sonora crashes it now shows the error (with a Copy button) so it can be sent to me
- Ticket chat redesigned: pill text box that grows and sits above the keyboard, auto-scroll, instant send
- Sonora Admin: buttons follow the user state (Ban / Unban, Suspend / Remove suspension, ...), the admin can no longer ban or suspend themselves
- Sonora Admin: tickets chat, reports from moderators, moderator tag

## Part 4

**New**
- Sonora Admin: a small separate app to manage users, comments and dedications
- Users can be banned, suspended for N days, or sent a complaint (shown inside Sonora and sent by email if verified)
- Suspended accounts can't comment or dedicate

## Part 3

**New**
- Comments with Sonora ID: a "Sonora" tab next to the YouTube one, checked by AI before publishing (report / delete your own)
- Upcoming albums with a live countdown
- Favorite artists (heart on the artist page) and a Favorites page in Library
- Mashup (Explore): pick up to 4 songs, choose the part of each, play them in a row

## Part 2

**New**
- Settings reworked: animated header (notes pop out, the cookie spins and slows down, then settles into your profile picture)
- Settings pages: Style, Player, Advanced, Languages, Info (+ Manage for your account)
- Style: dynamic colors on/off, round color picker when off, light / dark / follow device
- New Material 3 loading indicator everywhere
- Pages now slide in from the right, like stock Android 14+ (no bounce)
- Blur at the bottom of the player cover
- Faint Sonora logo tinted with the cover color, in the player and in the lyrics image

## Part 1

**New**
- Sonora Framework, a separate app with no icon that manages Sonora ID accounts (installs with one tap from Sonora)
- Change password
- Connected devices (and disconnect, with password check)
- Change email (with a code)
- Multiple accounts, also from Android's account settings
- Profile picture, set from the Framework
- New login emails with device name, place and IP

**Sonora ID**
- Logging in from a new device sends you an email
- Changing the password signs out all other devices

**Install**
- F-Droid: https://realmike0.github.io/sonora/fdroid/
- Obtainium: add `https://github.com/realmike0/sonora` and turn on pre-releases
- Or download both APKs below (Sonora + SonoraFramework)

Bugs and ideas: https://t.me/sonoraclient
