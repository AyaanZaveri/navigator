package app.navigator.ui.player.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import app.navigator.R

// the circle flags web, expo and PlayerFlags.xcassets bundle (circle-flags, MIT),
// converted to vector drawables. regenerate this map with the drawables.
private val playerFlags: Map<String, Int> = mapOf(
  "AE" to R.drawable.player_flag_ae,
  "AR" to R.drawable.player_flag_ar,
  "AT" to R.drawable.player_flag_at,
  "AU" to R.drawable.player_flag_au,
  "BA" to R.drawable.player_flag_ba,
  "BD" to R.drawable.player_flag_bd,
  "BE" to R.drawable.player_flag_be,
  "BG" to R.drawable.player_flag_bg,
  "BR" to R.drawable.player_flag_br,
  "CA" to R.drawable.player_flag_ca,
  "CH" to R.drawable.player_flag_ch,
  "CL" to R.drawable.player_flag_cl,
  "CN" to R.drawable.player_flag_cn,
  "CO" to R.drawable.player_flag_co,
  "CY" to R.drawable.player_flag_cy,
  "CZ" to R.drawable.player_flag_cz,
  "DE" to R.drawable.player_flag_de,
  "DK" to R.drawable.player_flag_dk,
  "EE" to R.drawable.player_flag_ee,
  "EG" to R.drawable.player_flag_eg,
  "ES" to R.drawable.player_flag_es,
  "EU" to R.drawable.player_flag_eu,
  "FI" to R.drawable.player_flag_fi,
  "FR" to R.drawable.player_flag_fr,
  "GB" to R.drawable.player_flag_gb,
  "GR" to R.drawable.player_flag_gr,
  "HK" to R.drawable.player_flag_hk,
  "HR" to R.drawable.player_flag_hr,
  "HU" to R.drawable.player_flag_hu,
  "ID" to R.drawable.player_flag_id,
  "IE" to R.drawable.player_flag_ie,
  "IL" to R.drawable.player_flag_il,
  "IN" to R.drawable.player_flag_in,
  "IQ" to R.drawable.player_flag_iq,
  "IR" to R.drawable.player_flag_ir,
  "IS" to R.drawable.player_flag_is,
  "IT" to R.drawable.player_flag_it,
  "JO" to R.drawable.player_flag_jo,
  "JP" to R.drawable.player_flag_jp,
  "KR" to R.drawable.player_flag_kr,
  "LB" to R.drawable.player_flag_lb,
  "LT" to R.drawable.player_flag_lt,
  "LU" to R.drawable.player_flag_lu,
  "LV" to R.drawable.player_flag_lv,
  "MA" to R.drawable.player_flag_ma,
  "ME" to R.drawable.player_flag_me,
  "MO" to R.drawable.player_flag_mo,
  "MX" to R.drawable.player_flag_mx,
  "MY" to R.drawable.player_flag_my,
  "NL" to R.drawable.player_flag_nl,
  "NO" to R.drawable.player_flag_no,
  "NZ" to R.drawable.player_flag_nz,
  "PE" to R.drawable.player_flag_pe,
  "PH" to R.drawable.player_flag_ph,
  "PK" to R.drawable.player_flag_pk,
  "PL" to R.drawable.player_flag_pl,
  "PR" to R.drawable.player_flag_pr,
  "PT" to R.drawable.player_flag_pt,
  "RO" to R.drawable.player_flag_ro,
  "RS" to R.drawable.player_flag_rs,
  "RU" to R.drawable.player_flag_ru,
  "SA" to R.drawable.player_flag_sa,
  "SE" to R.drawable.player_flag_se,
  "SG" to R.drawable.player_flag_sg,
  "SI" to R.drawable.player_flag_si,
  "SK" to R.drawable.player_flag_sk,
  "TH" to R.drawable.player_flag_th,
  "TR" to R.drawable.player_flag_tr,
  "TW" to R.drawable.player_flag_tw,
  "UA" to R.drawable.player_flag_ua,
  "US" to R.drawable.player_flag_us,
  "VE" to R.drawable.player_flag_ve,
  "VN" to R.drawable.player_flag_vn,
  "XK" to R.drawable.player_flag_xk,
  "ZA" to R.drawable.player_flag_za,
)

/** True when a flag for [region] ships with the app. */
fun hasPlayerFlag(region: String): Boolean = region.uppercase() in playerFlags

/**
 * The 20dp circle flag for a track's region. Decorative: the row reads the
 * language name. Draws nothing for a region the app has no flag for.
 */
@Composable
fun PlayerFlag(region: String, modifier: Modifier = Modifier) {
  val drawable = playerFlags[region.uppercase()] ?: return
  Image(painterResource(drawable), contentDescription = null, modifier = modifier.fillMaxSize())
}
