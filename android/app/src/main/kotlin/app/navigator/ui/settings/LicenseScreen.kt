package app.navigator.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.HapticFeedback
import app.navigator.core.Lucide
import app.navigator.platform.LocalHaptics
import app.navigator.ui.components.CreditLogoView
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.groupedSection
import app.navigator.ui.navigation.AppRouter
import app.navigator.ui.navigation.LocalAppRouter
import app.navigator.ui.theme.NavigatorTheme
import app.navigator.ui.theme.Spacing
import app.navigator.ui.theme.TypeRole

/**
 * One entry (`Route.License`), ported from `LicenseView`. Software shows its
 * version, license and source link, then each license file in its own
 * section. A service shows what Navigator uses it for, a link to its
 * website and its notice.
 */
@Composable
fun LicenseScreen(id: String) {
  val license = remember(id) { BundledLicense.all.firstOrNull { it.id == id } }
  val haptics = LocalHaptics.current
  val uriHandler = LocalUriHandler.current
  val resources = LocalResources.current
  val assets = LocalContext.current.assets
  val texts = remember(license) { license?.texts(assets).orEmpty() }
  var openFailed by remember { mutableStateOf(false) }

  val open: (String) -> Unit = { url ->
    haptics.play(HapticFeedback.selection)
    // no browser can handle the link on some devices; say so instead of failing silently.
    runCatching { uriHandler.openUri(url) }.onFailure { openFailed = true }
  }

  SettingsPage(title = license?.name ?: stringResource(R.string.license_title)) {
    if (license == null) {
      item(key = "missing") {
        Text(
          resources.getString(R.string.licenses_missing),
          modifier = Modifier
            .fillMaxWidth()
            .padding(Spacing.xxl),
          style = TypeRole.caption.style,
          color = NavigatorTheme.palette.mutedForeground,
          textAlign = TextAlign.Center,
        )
      }
      return@SettingsPage
    }

    item(key = "logo") {
      Box(
        Modifier
          .fillMaxWidth()
          .padding(top = Spacing.xxl),
        contentAlignment = Alignment.Center,
      ) { CreditLogoView(license.logo, size = 56.dp) }
    }
    val service = license.kind == BundledLicense.Kind.service
    val footer = when {
      !service && texts.isEmpty() && license.licenseURL == null && license.license != null ->
        resources.getString(R.string.licenses_no_file, license.license)
      license.noteRes != null -> resources.getString(license.noteRes)
      else -> null
    }
    groupedSection(key = "details", footer = footer) {
      license.version?.let { valueRow("version", resources.getString(R.string.licenses_version), it) }
      license.license?.let {
        valueRow("license", resources.getString(if (service) R.string.licenses_data_license else R.string.licenses_license), it)
      }
      license.useRes?.let { valueRow("use", resources.getString(R.string.licenses_used_for), resources.getString(it)) }
      license.url?.let { url ->
        linkRow("link", resources.getString(if (service) R.string.licenses_visit_website else R.string.licenses_view_source)) { open(url) }
      }
      license.licenseURL?.let { url ->
        // the license file shows below when bundled; the link stays for services and
        // for software whose text is not bundled yet.
        if (service || texts.isEmpty()) {
          linkRow("license-link", resources.getString(if (service) R.string.licenses_view_data_license else R.string.licenses_view_license)) { open(url) }
        }
      }
    }
    texts.forEachIndexed { index, text ->
      groupedSection(
        key = "text-$index",
        header = if (texts.size > 1) resources.getString(R.string.licenses_file_of, index + 1, texts.size) else null,
      ) {
        row(key = "text") {
          SelectionContainer(Modifier.weight(1f)) {
            Text(
              BundledLicense.reflow(text),
              modifier = Modifier.padding(vertical = Spacing.xs),
              style = TypeRole.listNote.style,
              color = NavigatorTheme.palette.foreground,
            )
          }
        }
      }
    }
  }

  if (openFailed) {
    AlertDialog(
      onDismissRequest = { openFailed = false },
      confirmButton = { TextButton(onClick = { openFailed = false }) { Text(stringResource(R.string.licenses_ok)) } },
      title = { Text(stringResource(R.string.licenses_open_failed)) },
    )
  }
}

/** A row that opens a link in the browser, with the external link icon. */
internal fun app.navigator.ui.components.GroupedSectionScope.linkRow(key: String, label: String, onClick: () -> Unit) {
  row(key = key, onClick = onClick) {
    Text(label, Modifier.weight(1f))
    LucideIcon(Lucide.externalLink, size = 17.dp, tint = NavigatorTheme.palette.mutedForeground)
  }
}

@Preview(heightDp = 640)
@Composable
private fun LicenseScreenPreview() {
  NavigatorTheme(darkTheme = false) {
    androidx.compose.runtime.CompositionLocalProvider(LocalAppRouter provides AppRouter()) { LicenseScreen("theintrodb") }
  }
}
