package app.navigator.core

/** Remaining time on a started title, as `mobile/lib/time-left.ts` writes it. */
public object TimeLeft {
  /** The remaining time as shown and as VoiceOver reads it. */
  public data class Label(val label: String, val spoken: String)

  /**
   * `42m left`, `1h left` or `1h 5m left`, and the spoken form for
   * VoiceOver (`1 hour 5 minutes left`).
   */
  public fun format(minutes: Int): Label {
    val duration = TitleFormat.duration(minutes = minutes)
    return Label("${duration.text} left", "${duration.spoken} left")
  }
}
