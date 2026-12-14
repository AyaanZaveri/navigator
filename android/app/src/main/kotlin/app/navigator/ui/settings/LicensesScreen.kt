package app.navigator.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import app.navigator.R
import app.navigator.core.Route
import app.navigator.ui.components.CreditLogoView
import app.navigator.ui.components.DisclosureChevron
import app.navigator.ui.components.SubtitleRow
import app.navigator.ui.components.groupedSection
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.NavigatorTheme

// parity: settings.licenses
/**
 * The open source list (`Route.Licenses`), ported from `LicensesView`: one
 * section per group and a row per item with its logo, version and
 * license. Each row opens `Route.License(id)`.
 */
@Composable
fun LicensesScreen() {
  val router = LocalAppRouter.current
  val resources = LocalResources.current
  SettingsPage(title = stringResource(R.string.licenses_page_title)) {
    for ((group, entries) in BundledLicense.sections) {
      groupedSection(
        key = group.rawValue,
        header = resources.getString(group.titleRes),
        footer = when (group) {
          LicenseGroup.packages -> resources.getString(R.string.licenses_packages_footer)
          LicenseGroup.services -> resources.getString(R.string.licenses_services_footer)
          else -> null
        },
      ) {
        for (license in entries) {
          val summary = license.summary(license.useRes?.let(resources::getString))
          row(
            key = license.id,
            onClick = { router.open(Route.License(license.id)) },
            onClickLabel = resources.getString(
              if (license.kind == BundledLicense.Kind.service) R.string.licenses_open_service else R.string.licenses_open_software,
            ),
          ) {
            CreditLogoView(license.logo, size = LicenseLogoSize)
            SubtitleRow(license.name, summary, Modifier.weight(1f))
            DisclosureChevron()
          }
        }
      }
    }
  }
}

@Preview(heightDp = 720)
@Composable
private fun LicensesScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    androidx.compose.runtime.CompositionLocalProvider(LocalAppRouter provides AppRouter()) { LicensesScreen() }
  }
}
