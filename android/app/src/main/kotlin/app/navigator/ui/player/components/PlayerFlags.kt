package app.navigator.ui.player.components

import androidx.annotation.DrawableRes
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
  "AF" to R.drawable.player_flag_af,
  "AL" to R.drawable.player_flag_al,
  "AR" to R.drawable.player_flag_ar,
  "AT" to R.drawable.player_flag_at,
  "AU" to R.drawable.player_flag_au,
  "BA" to R.drawable.player_flag_ba,
  "BD" to R.drawable.player_flag_bd,
  "BE" to R.drawable.player_flag_be,
  "BG" to R.drawable.player_flag_bg,
  "BO" to R.drawable.player_flag_bo,
  "BR" to R.drawable.player_flag_br,
  "BY" to R.drawable.player_flag_by,
  "CA" to R.drawable.player_flag_ca,
  "CH" to R.drawable.player_flag_ch,
  "CL" to R.drawable.player_flag_cl,
  "CN" to R.drawable.player_flag_cn,
  "CO" to R.drawable.player_flag_co,
  "CR" to R.drawable.player_flag_cr,
  "CU" to R.drawable.player_flag_cu,
  "CW" to R.drawable.player_flag_cw,
  "CY" to R.drawable.player_flag_cy,
  "CZ" to R.drawable.player_flag_cz,
  "DE" to R.drawable.player_flag_de,
  "DK" to R.drawable.player_flag_dk,
  "DO" to R.drawable.player_flag_do,
  "DZ" to R.drawable.player_flag_dz,
  "EC" to R.drawable.player_flag_ec,
  "EE" to R.drawable.player_flag_ee,
  "EG" to R.drawable.player_flag_eg,
  "ES" to R.drawable.player_flag_es,
  "ET" to R.drawable.player_flag_et,
  "EU" to R.drawable.player_flag_eu,
  "FI" to R.drawable.player_flag_fi,
  "FR" to R.drawable.player_flag_fr,
  "GB" to R.drawable.player_flag_gb,
  "GB-ENG" to R.drawable.player_flag_gb_eng,
  "GB-SCT" to R.drawable.player_flag_gb_sct,
  "GB-WLS" to R.drawable.player_flag_gb_wls,
  "GH" to R.drawable.player_flag_gh,
  "GR" to R.drawable.player_flag_gr,
  "GT" to R.drawable.player_flag_gt,
  "HK" to R.drawable.player_flag_hk,
  "HN" to R.drawable.player_flag_hn,
  "HR" to R.drawable.player_flag_hr,
  "HT" to R.drawable.player_flag_ht,
  "HU" to R.drawable.player_flag_hu,
  "ID" to R.drawable.player_flag_id,
  "IE" to R.drawable.player_flag_ie,
  "IL" to R.drawable.player_flag_il,
  "IN" to R.drawable.player_flag_in,
  "IQ" to R.drawable.player_flag_iq,
  "IR" to R.drawable.player_flag_ir,
  "IS" to R.drawable.player_flag_is,
  "IT" to R.drawable.player_flag_it,
  "JM" to R.drawable.player_flag_jm,
  "JO" to R.drawable.player_flag_jo,
  "JP" to R.drawable.player_flag_jp,
  "KE" to R.drawable.player_flag_ke,
  "KR" to R.drawable.player_flag_kr,
  "KW" to R.drawable.player_flag_kw,
  "LB" to R.drawable.player_flag_lb,
  "LK" to R.drawable.player_flag_lk,
  "LT" to R.drawable.player_flag_lt,
  "LU" to R.drawable.player_flag_lu,
  "LV" to R.drawable.player_flag_lv,
  "LY" to R.drawable.player_flag_ly,
  "MA" to R.drawable.player_flag_ma,
  "ME" to R.drawable.player_flag_me,
  "MK" to R.drawable.player_flag_mk,
  "MO" to R.drawable.player_flag_mo,
  "MT" to R.drawable.player_flag_mt,
  "MX" to R.drawable.player_flag_mx,
  "MY" to R.drawable.player_flag_my,
  "NG" to R.drawable.player_flag_ng,
  "NI" to R.drawable.player_flag_ni,
  "NL" to R.drawable.player_flag_nl,
  "NO" to R.drawable.player_flag_no,
  "NP" to R.drawable.player_flag_np,
  "NZ" to R.drawable.player_flag_nz,
  "OM" to R.drawable.player_flag_om,
  "PA" to R.drawable.player_flag_pa,
  "PE" to R.drawable.player_flag_pe,
  "PH" to R.drawable.player_flag_ph,
  "PK" to R.drawable.player_flag_pk,
  "PL" to R.drawable.player_flag_pl,
  "PR" to R.drawable.player_flag_pr,
  "PS" to R.drawable.player_flag_ps,
  "PT" to R.drawable.player_flag_pt,
  "PY" to R.drawable.player_flag_py,
  "QA" to R.drawable.player_flag_qa,
  "RO" to R.drawable.player_flag_ro,
  "RS" to R.drawable.player_flag_rs,
  "RU" to R.drawable.player_flag_ru,
  "SA" to R.drawable.player_flag_sa,
  "SE" to R.drawable.player_flag_se,
  "SG" to R.drawable.player_flag_sg,
  "SI" to R.drawable.player_flag_si,
  "SK" to R.drawable.player_flag_sk,
  "SO" to R.drawable.player_flag_so,
  "SV" to R.drawable.player_flag_sv,
  "SY" to R.drawable.player_flag_sy,
  "TH" to R.drawable.player_flag_th,
  "TN" to R.drawable.player_flag_tn,
  "TR" to R.drawable.player_flag_tr,
  "TT" to R.drawable.player_flag_tt,
  "TW" to R.drawable.player_flag_tw,
  "UA" to R.drawable.player_flag_ua,
  "US" to R.drawable.player_flag_us,
  "UY" to R.drawable.player_flag_uy,
  "VE" to R.drawable.player_flag_ve,
  "VN" to R.drawable.player_flag_vn,
  "XK" to R.drawable.player_flag_xk,
  "YE" to R.drawable.player_flag_ye,
  "ZA" to R.drawable.player_flag_za,
)

/** The flag for [region], or null when the app has none. */
@DrawableRes
internal fun playerFlagDrawable(region: String): Int? = playerFlags[region.uppercase()]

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
