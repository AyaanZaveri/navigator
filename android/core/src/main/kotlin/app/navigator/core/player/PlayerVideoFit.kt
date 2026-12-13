package app.navigator.core.player

/**
 * How the picture fills the screen. The chrome button cycles Fit, Fill,
 * Stretch, as in `mobile/lib/player-presentation.ts`.
 */
public enum class PlayerVideoFit {
  fit,
  fill,
  stretch,
  ;

  public val label: String
    get() = when (this) {
      fit -> "Fit"
      fill -> "Fill"
      stretch -> "Stretch"
    }

  public val next: PlayerVideoFit
    get() = entries[(ordinal + 1) % entries.size]
}
