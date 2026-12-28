# Openfy

Music from YouTube on your phone, with a small AI DJ that learns your taste.

- **The DJ** plays music without end. A song you play to the end is neutral, a song you skip is not your music (the sooner, the clearer), a heart or a high rating is what you love. After every song it chooses again.
- **Find my taste**: name creators you like (or skip that), rate songs of very different genres from 1 to 10, and get a playlist made for you.
- **Playlists**, liked songs, search, and any song as an **MP3** in Music/Openfy on your phone.
- Plays with the screen off, with the buttons on the lock screen and on headphones.

There is no account. What you listen to and what the DJ learned stay on the phone.

## The AI

It is two small parts, and both run on the phone:

- **The ear**: [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) by Google (4 MB, Apache 2.0) listens to three moments of a song and hears genres, instruments and moods.
- **The taste**: a Bayesian model (`core/.../Taste.kt`) that learns from every skip, finish, heart and rating in a moment. It knows how unsure it is, and tries new music where that's worth it.

## Building

`gradle :app:assembleRelease` makes the APK. `gradle -PcoreOnly :core:test` tests the DJ, the library and the MP3 maker without the Android SDK. CI uses the app like a person on Android 11 and 15 with a pretend YouTube (`tests/`). Every merge to main makes a release.

YouTube is read with [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor); when YouTube changes something, raise its version in `youtube/build.gradle.kts`.

GPL-3.0-or-later. MP3s are made with LAME ([jump3r](https://github.com/Sciss/jump3r), LGPL).
