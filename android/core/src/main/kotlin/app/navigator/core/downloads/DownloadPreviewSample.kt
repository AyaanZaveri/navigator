package app.navigator.core

/** One sample download for `DownloadManager.showPreview(_:)`. */
public data class DownloadPreviewSample(
  val item: MediaItem,
  val state: DownloadState = DownloadState.ready,
  val expectedBytes: Long,
  /** The fraction of the file received, from 0 to 1. */
  val received: Double = 1.0,
  val bytesPerSecond: Double = 0.0,
  val durationSeconds: Double? = null,
  /** The fraction watched, from 0 to 1. */
  val watched: Double = 0.0,
  val isPlayed: Boolean = false,
  val versionTitle: String? = null,
  val technicalLine: String? = null,
  /** Web image URLs, since samples have no saved files. */
  val artwork: Map<DownloadArtwork, String> = emptyMap(),
) {
  internal companion object {
    /** The account every sample belongs to. It points nowhere. */
    val account: DownloadAccount = DownloadAccount(server = "https://preview.invalid", userID = "preview")
  }
}
