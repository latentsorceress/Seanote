# SeaNotes

A small Android notes app for people who keep their notes as plain Markdown
files in [Seafile](https://www.seafile.com/). Your notes stay ordinary `.md`
files; SeaNotes edits them on your phone and keeps them in sync with a
Seafile library or folder.

**SeaNotes is an independent project and is not affiliated with or endorsed
by Seafile Ltd.**

## Features

- **Plain files, no lock-in.** Every note is a `.md` file. Stop using the app
  and your notes are still just files in your library.
- **Two-way sync** with any Seafile server, in the background (every 15
  minutes) and on demand. If a note changed on both sides, the remote copy is
  kept next to yours as a "(conflict …)" note, so nothing is silently lost.
- **Multiple locations.** Point the app at a whole library or a single folder,
  and switch between several of them.
- **Markdown editor** with live syntax highlighting, a formatting toolbar,
  list/task continuation on Enter, indent/outdent and undo/redo.
- **Rendered view** with headings, lists, tappable task checkboxes, code,
  links, images and `[[wiki links]]` between notes.
- **Attachments.** Add images and files to a note; they're uploaded to the
  library and linked from the note. Images show inline.
- **Share to SeaNotes.** Send text, links or images from any app, or use the
  text-selection menu, to save them as a note.
- Material 3 interface with light and dark themes.

## Requirements

- Android 8.0 (API 26) or newer
- A Seafile server you can sign in to (two-factor authentication is
  supported). Encrypted libraries are not supported.

## Install

Grab the latest APK from the
[releases](https://github.com/latentsorceress/Seanote/releases) and
open it on your device (you'll need to allow installing from your browser or
file manager).

Debug and release builds are signed with different keys and can't update each
other. Sync before switching, because unsynced notes only exist in the app's
storage.

## Getting started

1. Open the app and enter your Seafile server address, username and password
   (plus your one-time code if you use 2FA).
2. Add a location: choose a library and, optionally, a folder inside it.
3. Your notes download and you can start writing.

SeaNotes stores an access token on the device, not your password.

## Building from source

You need JDK 17 and the Android SDK (platform 37).

```bash
./gradlew assembleDebug      # app/build/outputs/apk/debug/
./gradlew assembleRelease    # app/build/outputs/apk/release/
```

Release builds are signed if a `keystore.properties` file exists in the
project root (copy `keystore.properties.example` and fill it in). Without it
the release APK is left unsigned. The keystore and its passwords are
gitignored; keep your own backup, because losing the key means updates can
no longer install over existing installs.

### CI

`.github/workflows/build.yml` runs lint and a debug build on every pull
request. Merging a new `versionName` to `main` publishes a signed release,
with its notes from `CHANGELOG.md`. For signing, set these Actions secrets:
`KEYSTORE_FILE` (the keystore, base64-encoded), `KEYSTORE_PASSWORD`,
`KEY_ALIAS`, `KEY_PASSWORD`.

## Privacy

SeaNotes talks only to the Seafile server you configure. It has no analytics,
no ads and no other network connections. Your access token is only sent to
that server.

## License

SeaNotes is licensed under the [GNU General Public License v3.0](LICENSE).

## Support

If this is useful, you can [buy me a coffee on Ko-fi](https://ko-fi.com/latentsorceress).
