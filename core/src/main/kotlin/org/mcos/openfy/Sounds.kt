// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import kotlin.math.ln

/**
 * What the listening AI (YAMNet, Apache 2.0, assets/yamnet.tflite, 4 MB) can hear in music: its
 * classes for voices, instruments, genres and moods. The other classes (dogs, cars…) are left out.
 */
object Sounds {
    /** YAMNet hears 0.975 s at a time: this many samples, one channel, 16000 a second. */
    const val RATE = 16000
    const val WINDOW = 15600
    const val CLASSES = 521

    private val VOICES = 24..32
    private val MUSIC = 132..276
    private val INDEX = VOICES.toList() + MUSIC.toList()
    val SIZE = INDEX.size

    /** YAMNet's scores (0 to 1 for each of its classes) of several moments of a song, as one vector. */
    fun of(scores: List<FloatArray>): FloatArray {
        require(scores.isNotEmpty() && scores.all { it.size == CLASSES })
        // (the scores of genres are small, so their size matters more than their difference)
        return FloatArray(SIZE) { i ->
            val mean = scores.sumOf { it[INDEX[i]].toDouble() } / scores.size
            ((ln(mean.coerceIn(0.0, 1.0) + FLOOR) - ln(FLOOR)) / -ln(FLOOR)).toFloat().coerceIn(0f, 1f)
        }
    }

    private const val FLOOR = 1e-4

    val NAMES = listOf(
        "Singing",
        "Choir",
        "Yodeling",
        "Chant",
        "Mantra",
        "Child singing",
        "Synthetic singing",
        "Rapping",
        "Humming",
        "Music",
        "Musical instrument",
        "Plucked string instrument",
        "Guitar",
        "Electric guitar",
        "Bass guitar",
        "Acoustic guitar",
        "Steel guitar, slide guitar",
        "Tapping (guitar technique)",
        "Strum",
        "Banjo",
        "Sitar",
        "Mandolin",
        "Zither",
        "Ukulele",
        "Keyboard (musical)",
        "Piano",
        "Electric piano",
        "Organ",
        "Electronic organ",
        "Hammond organ",
        "Synthesizer",
        "Sampler",
        "Harpsichord",
        "Percussion",
        "Drum kit",
        "Drum machine",
        "Drum",
        "Snare drum",
        "Rimshot",
        "Drum roll",
        "Bass drum",
        "Timpani",
        "Tabla",
        "Cymbal",
        "Hi-hat",
        "Wood block",
        "Tambourine",
        "Rattle (instrument)",
        "Maraca",
        "Gong",
        "Tubular bells",
        "Mallet percussion",
        "Marimba, xylophone",
        "Glockenspiel",
        "Vibraphone",
        "Steelpan",
        "Orchestra",
        "Brass instrument",
        "French horn",
        "Trumpet",
        "Trombone",
        "Bowed string instrument",
        "String section",
        "Violin, fiddle",
        "Pizzicato",
        "Cello",
        "Double bass",
        "Wind instrument, woodwind instrument",
        "Flute",
        "Saxophone",
        "Clarinet",
        "Harp",
        "Bell",
        "Church bell",
        "Jingle bell",
        "Bicycle bell",
        "Tuning fork",
        "Chime",
        "Wind chime",
        "Change ringing (campanology)",
        "Harmonica",
        "Accordion",
        "Bagpipes",
        "Didgeridoo",
        "Shofar",
        "Theremin",
        "Singing bowl",
        "Scratching (performance technique)",
        "Pop music",
        "Hip hop music",
        "Beatboxing",
        "Rock music",
        "Heavy metal",
        "Punk rock",
        "Grunge",
        "Progressive rock",
        "Rock and roll",
        "Psychedelic rock",
        "Rhythm and blues",
        "Soul music",
        "Reggae",
        "Country",
        "Swing music",
        "Bluegrass",
        "Funk",
        "Folk music",
        "Middle Eastern music",
        "Jazz",
        "Disco",
        "Classical music",
        "Opera",
        "Electronic music",
        "House music",
        "Techno",
        "Dubstep",
        "Drum and bass",
        "Electronica",
        "Electronic dance music",
        "Ambient music",
        "Trance music",
        "Music of Latin America",
        "Salsa music",
        "Flamenco",
        "Blues",
        "Music for children",
        "New-age music",
        "Vocal music",
        "A capella",
        "Music of Africa",
        "Afrobeat",
        "Christian music",
        "Gospel music",
        "Music of Asia",
        "Carnatic music",
        "Music of Bollywood",
        "Ska",
        "Traditional music",
        "Independent music",
        "Song",
        "Background music",
        "Theme music",
        "Jingle (music)",
        "Soundtrack music",
        "Lullaby",
        "Video game music",
        "Christmas music",
        "Dance music",
        "Wedding music",
        "Happy music",
        "Sad music",
        "Tender music",
        "Exciting music",
        "Angry music",
        "Scary music",
    )

    /** The names that describe a taste in words ("Techno", "Sad"), and how to say them. */
    val WORDS: Map<Int, String> = NAMES.withIndex().filter { (_, n) ->
        n in setOf("Rapping", "Choir", "Orchestra", "Piano", "Synthesizer", "Electric guitar", "Acoustic guitar", "Saxophone") ||
            NAMES.indexOf(n) in NAMES.indexOf("Pop music")..NAMES.indexOf("Scary music") &&
            n !in setOf("Song", "Background music", "Theme music", "Jingle (music)", "Music for children", "Vocal music",
                "Electronica", "Independent music", "Traditional music", "Wedding music")
    }.associate { (i, n) -> i to n.removePrefix("Music of ").removeSuffix(" music") }
}
