// SPDX-License-Identifier: GPL-3.0-or-later
package org.mcos.openfy

import org.junit.Assert.assertEquals
import org.junit.Test

class NamesTest {
    @Test fun `finds the artist in what people call their videos`() {
        fun check(by: String, called: String, artist: String, title: String) = assertEquals(artist to title, YouTube.names(by, called))
        check("Daft Punk", "One More Time", "Daft Punk", "One More Time")
        check("Queen - Topic", "Bohemian Rhapsody - Remastered 2011", "Queen", "Bohemian Rhapsody - Remastered 2011")
        check("estoners", "Barrington Levy - Murderer", "Barrington Levy", "Murderer")
        check("RadioheadVEVO", "Radiohead - Creep (Official Video) [HD]", "Radiohead", "Creep")
        check("Modjo", "Lady - Modjo (Official Audio)", "Modjo", "Lady")
        check("Somebody", "Faded (8D Audio)", "Somebody", "Faded (8D Audio)")
        check("X", "(Official Video)", "X", "(Official Video)")
        check("Release", "I Feel Love (12\" Version)", "Release", "I Feel Love (12\" Version)")
    }
}
