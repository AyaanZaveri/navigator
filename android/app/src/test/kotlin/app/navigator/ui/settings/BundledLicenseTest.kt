package app.navigator.ui.settings

import app.navigator.core.PlaybackPreferenceValues
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

class BundledLicenseTest {
  @Test
  fun `reflow joins wrapped lines and keeps paragraphs and list items`() {
    val text = "Permission is hereby granted,\nfree of charge.\n\n1. First item\n   continues here\n2. Second item\n\n\n"
    assertEquals("Permission is hereby granted, free of charge.\n\n1. First item continues here\n2. Second item", BundledLicense.reflow(text))
  }

  @Test
  fun `reflow starts bullets on their own line`() {
    assertEquals("Includes:\n- one\n- two", BundledLicense.reflow("Includes:\n- one\n- two"))
    assertEquals("(a) first\n(b) second", BundledLicense.reflow("(a) first\n(b) second"))
  }

  @Test
  fun `summary shows version and license, or a service's use`() {
    val lucide = BundledLicense.all.first { it.id == "lucide" }
    assertEquals("1.82.0 · ISC", lucide.summary(use = null))
    val skipdb = BundledLicense.all.first { it.id == "skipdb" }
    assertEquals("Skip timings", skipdb.summary(use = "Skip timings"))
  }

  @Test
  fun `sections follow the group order and sort names`() {
    val sections = BundledLicense.sections
    assertEquals(LicenseGroup.entries.filter { group -> BundledLicense.all.any { it.group == group } }, sections.map { it.first })
    for ((_, entries) in sections) {
      assertEquals(entries.map { it.name }.sortedWith(String.CASE_INSENSITIVE_ORDER), entries.map { it.name })
    }
  }

  @Test
  fun `ids are unique and every skip provider has a credit`() {
    assertEquals(BundledLicense.all.size, BundledLicense.all.map { it.id }.toSet().size)
    for (source in PlaybackPreferenceValues.onlineSources) {
      assertNotNull(BundledLicense.all.firstOrNull { it.id == source.creditID }, source.rawValue)
    }
  }

  @Test
  fun `services carry a use and a note`() {
    for (license in BundledLicense.all.filter { it.kind == BundledLicense.Kind.service }) {
      assertNotNull(license.useRes, license.id)
      assertNotNull(license.noteRes, license.id)
      assertTrue(license.group == LicenseGroup.services)
    }
  }
}
