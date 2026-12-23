package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OpenSourceLicensesTest {
    private val folder = File("src/main/assets/licenses")

    @Test fun everyPackagedLicenseIsShown() {
        assertEquals(folder.list()!!.toSet(), LicenseFile.entries.map { it.file }.toSet())
    }

    @Test fun noWordOfALicenseIsLost() {
        val word = Regex("[\\p{L}\\p{N}]+")
        for (license in LicenseFile.entries) {
            val text = File(folder, license.file).readText()
            val paragraphs = license.paragraphs(text)
            assertEquals(license.file, word.findAll(text).map { it.value }.toList(),
                word.findAll(paragraphs.joinToString("\n")).map { it.value }.toList())
            assertTrue(license.file, paragraphs.size > 3)
        }
    }

    @Test fun theNoticesKeepEachAddressOnItsOwnLine() {
        val lines = LicenseFile.Notices.paragraphs(File(folder, LicenseFile.Notices.file).readText()).flatMap { it.lines() }
        assertTrue(lines.filter { "https://" in it }.all { it.startsWith("https://") || it.startsWith("Source: ") })
    }

    @Test fun wrappedLinesRunOnWhileShortOnesAndListsKeepTheirBreaks() {
        assertEquals(listOf("5. Termination", "The rights granted under this License will terminate automatically if You fail to comply.\n" +
            "* Neither the name nor any of the marks may be used here", "A library\nCopyright Someone", "Disclaimer\nWithout warranty of any kind"),
            licenseParagraphs("5. Termination\n--------------\n\n" +
                "The rights granted under this License will terminate automatically\nif You fail to comply.\n" +
                "* Neither the name nor any of the marks may be used here\n\n\nA library\nCopyright Someone\n\n" +
                "****************\n*              *\n*  Disclaimer                   *\n*  ----------    *\n*  Without warranty of any kind *\n"))
    }
}
