package app.navigator.ui.settings

import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.navigator.R
import app.navigator.core.Lucide
import app.navigator.core.MetadataPreferences
import app.navigator.core.MetadataProvider
import app.navigator.core.MetadataSettings
import app.navigator.ui.components.DisclosureChevron
import app.navigator.ui.components.LucideIcon
import app.navigator.ui.components.SubtitleRow
import app.navigator.ui.components.groupedSection
import app.navigator.ui.theme.NavigatorTheme

// parity: settings.metadata-sources
/** What the metadata section shows, gathered from `MetadataSettings` and the screen. */
internal data class MetadataSectionState(
  val status: MetadataSettings.Status,
  val preferences: MetadataPreferences,
  val isSaving: Boolean,
  /** The provider being saved, which shows a spinner in place of the check. */
  val pending: MetadataProvider? = null,
  val error: String? = null,
  /** A connected Seerr supplies the titles outside the library. */
  val seerrConnected: Boolean = false,
)

/**
 * The metadata source as a list of options with a check, then a row per API
 * key that opens [MetadataCredentialScreen]. Ported from
 * `MetadataSettingsSection.swift`.
 */
internal fun LazyListScope.metadataSettingsSection(
  resources: Resources,
  state: MetadataSectionState,
  onRetry: () -> Unit,
  onSelect: (MetadataProvider) -> Unit,
  onOpenCredential: (MetadataCredential) -> Unit,
) {
  val header = resources.getString(R.string.settings_metadata_header)
  when (state.status) {
    MetadataSettings.Status.loading -> groupedSection(key = "metadata-loading", header = header) {
      row(key = "loading") {
        CircularProgressIndicator(Modifier.size(18.dp), color = NavigatorTheme.palette.mutedForeground, strokeWidth = 2.dp)
        Text(resources.getString(R.string.settings_metadata_loading), color = NavigatorTheme.palette.mutedForeground)
      }
    }
    MetadataSettings.Status.unavailable -> groupedSection(
      key = "metadata-unavailable",
      header = header,
      footer = resources.getString(R.string.settings_metadata_unavailable),
      footerIsError = true,
    ) {
      buttonRow(key = "retry", label = resources.getString(R.string.settings_try_again), onClick = onRetry, centered = false)
    }
    MetadataSettings.Status.ready -> {
      groupedSection(
        key = "metadata-sources",
        header = header,
        footer = state.error ?: state.preferences.provider.selectionMessage(resources, state.seerrConnected),
        footerIsError = state.error != null,
      ) {
        for (provider in MetadataProvider.entries) {
          if (provider == MetadataProvider.tmdb && state.preferences.tmdbToken == null) {
            // without a token, tmdb cannot be selected. the row opens the token page instead,
            // so the fix is one tap away.
            row(
              key = "source-${provider.rawValue}",
              onClick = { onOpenCredential(MetadataCredential.tmdb) },
              onClickLabel = resources.getString(R.string.settings_metadata_open_tmdb),
            ) {
              SubtitleRow(provider.displayName, resources.getString(R.string.settings_metadata_needs_tmdb), Modifier.weight(1f))
              DisclosureChevron()
            }
          } else {
            val isSelected = state.preferences.provider == provider
            row(
              key = "source-${provider.rawValue}",
              onClick = if (state.isSaving) null else ({ onSelect(provider) }),
              role = Role.RadioButton,
            ) {
              Text(provider.displayName, Modifier.weight(1f).semantics { selected = isSelected })
              when {
                state.pending == provider ->
                  CircularProgressIndicator(Modifier.size(18.dp), color = NavigatorTheme.palette.mutedForeground, strokeWidth = 2.dp)
                isSelected -> LucideIcon(Lucide.check, size = 20.dp, strokeWidth = 2.5f, tint = NavigatorTheme.palette.primary)
              }
            }
          }
        }
      }
      groupedSection(
        key = "metadata-keys",
        header = resources.getString(R.string.settings_metadata_keys_header),
        footer = resources.getString(R.string.settings_metadata_keys_footer),
      ) {
        for (credential in MetadataCredential.entries) {
          navigationRow(
            key = credential.rawValue,
            label = credential.title,
            value = resources.getString(if (credential.value(state.preferences) == null) R.string.settings_metadata_not_set else R.string.settings_metadata_saved),
            onClick = { onOpenCredential(credential) },
          )
        }
      }
    }
  }
}

private fun MetadataProvider.selectionMessage(resources: Resources, seerrConnected: Boolean): String =
  if (this == MetadataProvider.jellyfin) {
    resources.getString(if (seerrConnected) R.string.settings_metadata_jellyfin_seerr_selected else R.string.settings_metadata_jellyfin_selected)
  } else {
    resources.getString(R.string.settings_metadata_provider_selected, displayName)
  }

/**
 * One API key that Settings edits, ported from the Swift enum. The raw
 * value is the `Route.MetadataCredential` id.
 */
enum class MetadataCredential(val rawValue: String) {
  tmdb("tmdb"),
  mdblist("mdblist"),
  ;

  /** The service name, a brand name in every language. */
  val title: String get() = if (this == tmdb) "TMDB" else "MDBList"

  @get:StringRes
  val labelRes: Int get() = if (this == tmdb) R.string.metadata_tmdb_label else R.string.metadata_mdblist_label

  @get:StringRes
  val placeholderRes: Int get() = if (this == tmdb) R.string.metadata_tmdb_placeholder else R.string.metadata_mdblist_placeholder

  @get:StringRes
  val replaceRes: Int get() = if (this == tmdb) R.string.metadata_tmdb_replace else R.string.metadata_mdblist_replace

  @get:StringRes
  val removeRes: Int get() = if (this == tmdb) R.string.metadata_tmdb_remove else R.string.metadata_mdblist_remove

  @get:StringRes
  val helpRes: Int get() = if (this == tmdb) R.string.metadata_tmdb_help else R.string.metadata_mdblist_help

  fun value(preferences: MetadataPreferences): String? = when (this) {
    tmdb -> preferences.tmdbToken
    mdblist -> preferences.mdbListKey
  }

  /**
   * [preferences] with this key set to [value], or removed when null. A new
   * TMDB token moves Cinemeta to TMDB, as before; Jellyfin stays the source
   * until it is changed in Settings. Removing the token moves TMDB back to
   * Jellyfin.
   */
  fun set(value: String?, preferences: MetadataPreferences): MetadataPreferences = when (this) {
    tmdb -> {
      val provider = when {
        value == null && preferences.provider == MetadataProvider.tmdb -> MetadataProvider.jellyfin
        value != null && preferences.provider == MetadataProvider.cinemeta -> MetadataProvider.tmdb
        else -> preferences.provider
      }
      MetadataPreferences(provider = provider, tmdbToken = value, mdbListKey = preferences.mdbListKey)
    }
    mdblist -> MetadataPreferences(provider = preferences.provider, tmdbToken = preferences.tmdbToken, mdbListKey = value)
  }

  companion object {
    fun fromRawValue(raw: String): MetadataCredential? = entries.firstOrNull { it.rawValue == raw }
  }
}
