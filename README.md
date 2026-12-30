# Openfy

Music from YouTube on your phone and your computer, with a small AI DJ that learns your taste. For Android, Linux (Arch, Debian and Fedora packages), Windows and Mac, on Intel/AMD and ARM.

**The Mac version is not tested.** Nobody has tried it on a real Mac, so parts of it may not work.

- **The DJ** plays music without end. A song you play to the end is neutral, a song you skip is not your music (the sooner, the clearer), a heart or a high rating is what you love. It only ever thinks about the next song: what you like, what played before it, and what you told it.
- **Tell the DJ** what you want in your own words: "more jazz", "less walker", "songs that are happy", "more like this". Name a song, a film or a game and its first song on YouTube comes next, just once, and not a remix or a cover. Each wish counts less with every song, until it is forgotten.
- **Never**: "never rap", "I hate country", or an artist. That stays until you take it back: the DJ listens first and does not play it, and Find my taste does not ask about it.
- **Find my taste**: name creators, songs and kinds of music you like (or skip that), rate songs of those and of very different genres from 1 to 10 for as long as you like, and the DJ goes on from there. It stops asking about genres you surely do not like and finds out what kind of the others you do.
- **Moods**: create as many as you like. Each one is a DJ of its own that starts from nothing and only learns while that mood is chosen. The name is only a name.
- **Playlists that never end**: the DJ knows that you like the songs you add, and near the end of a playlist it adds more like them. Skip one of its songs and it's out again.
- **Download playlist**: a switch that keeps a playlist (or your liked songs) as MP3s in Music/Openfy. Songs you add are downloaded, songs you take out are deleted. Any single song can be saved as an MP3 too.
- Search and liked songs. Any song can be rated from 1 to 10 at any time, while it plays or in a list, and the DJ learns it at once.
- On the phone it plays with the screen off, with the buttons on the lock screen and on headphones. On Linux the media keys and the player in the panel work.

- **Sync** between a phone and computers: press Sync on both, check that both show the same number, done. From then on playlists, liked songs, ratings, moods and what the DJs learned are the same on both, whenever Openfy is open on both in the same network.

There is no account. What you listen to and what the DJ learned stay on your devices: they sync directly with each other, encrypted (`core/.../Sync.kt`).

## The AI

It is two small parts, and both run on your device:

- **The ear**: [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) by Google (4 MB, Apache 2.0) listens to three moments of a song and hears genres, instruments and moods.
- **The taste**: a Bayesian model (`core/.../Taste.kt`) that learns from every skip, finish, heart and rating in a moment. It also compares every song with those you judged that sound most like it, so it knows that there is pop you love and pop you hate. It knows how unsure it is, and tries new music where that's worth it.

## Building

`gradle :app:assembleRelease` makes the APK. `gradle -PcoreOnly :core:test` tests the DJ, the library and the MP3 maker without the Android SDK. CI uses the app like a person on Android 11 and 15 with a pretend YouTube (`tests/`). Every merge to main makes a release.

`desktop/` is the app for computers (Java 17 or newer): `gradle -PnoAndroid :desktop:stage`, then `java -cp "out/lib/*" org.mcos.openfy.MainKt`. `packaging/` makes its packages, and `tests/desktop.py` uses the installed app like a person.

YouTube is read with [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor); when YouTube changes something, raise its version in `youtube/build.gradle.kts`.

GPL-3.0-or-later. MP3s are made with LAME ([jump3r](https://github.com/Sciss/jump3r), LGPL).
