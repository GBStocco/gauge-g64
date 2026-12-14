package br.com.gauge.wifi
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray

/**
 * Atualização do firmware e do app pela internet.
 *
 * Cada firmware publicado tem uma versão "G6.4.x" e o arquivo OTA
 * ".bin" anexado. O app consulta as versões publicadas, pega a mais recente que tenha um
 * ".bin", baixa e valida com as mesmas regras do arquivo manual
 * (marcador + SHA-256 no fim do arquivo, ver [Ota.image]).
 *
 * Baixar exige internet; enviar exige o Wi-Fi do gauge (Gauge-Setup, sem
 * internet). Por isso o app guarda o arquivo baixado e o envio continua
 * sendo manual, com confirmação, pelo fluxo normal da aba Firmware.
 */
object Update {
 /** Origem das atualizações publicadas. */
 const val repo = "GBStocco/gauge-g64"
 private const val api = "https://api.github.com/repos/$repo/releases?per_page=100"

 data class Release(val version: String, val fileName: String, val url: String, val size: Long, val notes: String)

 /** Compara versões "G6.4", "G6.4.1", "v6.4.2" etc. Retorna <0, 0 ou >0. */
 fun compare(a: String, b: String): Int {
  fun parts(s: String) = s.trim().removePrefix("fw-").removePrefix("G").removePrefix("v")
   .split('.').map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
  val x = parts(a); val y = parts(b)
  for (i in 0 until maxOf(x.size, y.size)) {
   val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
   if (d != 0) return d
  }
  return 0
 }

 private fun get(url: String): HttpURLConnection =
  (URL(url).openConnection() as HttpURLConnection).apply {
   connectTimeout = 10000; readTimeout = 60000
   setRequestProperty("Accept", "application/vnd.github+json")
   setRequestProperty("User-Agent", "Gauge-WiFi-OTA")
  }

 /**
  * Versão de firmware mais recente publicada, ou null se não houver
  * nenhuma com ".bin" anexado. Lança IllegalArgumentException com mensagem
  * pronta para o usuário quando a rede falha.
  */
 fun latest(): Release? = latestWith("fw-", ".bin")

 /** Versão mais recente do próprio app, com APK publicado. */
 fun latestApp(): Release? = latestWith("app-", ".apk")

 private fun latestWith(prefix: String, extension: String): Release? {
  // As releases "build-N" de cada compilação ocupam a lista: sem paginar,
  // as "app-"/"fw-" saem da primeira página e a atualização some em silêncio.
  var best: Release? = null
  for (page in 1..3) {
   val c = get("$api&page=$page")
   try {
    when (c.responseCode) {
     200 -> Unit
     403, 429 -> throw IllegalArgumentException("Muitas consultas por agora. Tente de novo em alguns minutos.")
     else -> throw IllegalArgumentException("O servidor de atualizações respondeu ${c.responseCode}. Confira a internet e tente de novo.")
    }
    val releases = JSONArray(c.inputStream.bufferedReader().readText())
    for (i in 0 until releases.length()) {
    val r = releases.getJSONObject(i)
    if (r.optBoolean("draft") || r.optBoolean("prerelease")) continue
    val tag = r.optString("tag_name")
    if (!tag.startsWith(prefix)) continue
    val assets = r.optJSONArray("assets") ?: continue
    for (j in 0 until assets.length()) {
     val a = assets.getJSONObject(j)
     val name = a.optString("name")
     if (!name.endsWith(extension, true)) continue
     val version = tag.removePrefix(prefix)
     val candidate = Release(version, name, a.optString("browser_download_url"), a.optLong("size"), r.optString("body").trim())
     if (best == null || compare(candidate.version, best.version) > 0) best = candidate
    }
    }
    if (releases.length() < 100) break
   } finally { c.disconnect() }
  }
  return best
 }

 /**
  * Baixa o ".bin" da versão e devolve os bytes já validados por
  * [Ota.image]. [progress] recebe 0..100.
  */
 fun download(release: Release, progress: (Int) -> Unit): ByteArray {
  require(release.url.startsWith("https://")) { "Endereço de download inválido." }
  val c = get(release.url)
  try {
   require(c.responseCode == 200) { "Download falhou (HTTP ${c.responseCode}). Tente de novo com internet." }
   val total = if (release.size > 0) release.size else c.contentLengthLong
   val out = java.io.ByteArrayOutputStream()
   val buf = ByteArray(16384)
   c.inputStream.use { input ->
    while (true) {
     val n = input.read(buf)
     if (n < 0) break
     out.write(buf, 0, n)
     require(out.size() <= Ota.max) { "Arquivo grande demais para o Gauge." }
     if (total > 0) progress((out.size() * 100L / total).toInt().coerceIn(0, 100))
    }
   }
   // Mesma validação do arquivo escolhido manualmente: marcador e SHA-256.
   return Ota.image(ByteArrayInputStream(out.toByteArray()))
  } finally { c.disconnect() }
 }

 /** Baixa um arquivo publicado para [destino] (usado no APK do app). */
 fun downloadToFile(release: Release, destino: java.io.File, progress: (Int) -> Unit) {
  require(release.url.startsWith("https://")) { "Endereço de download inválido." }
  val c = get(release.url)
  try {
   require(c.responseCode == 200) { "Download falhou (HTTP ${c.responseCode}). Tente de novo com internet." }
   val total = if (release.size > 0) release.size else c.contentLengthLong
   destino.parentFile?.mkdirs()
   var done = 0L
   c.inputStream.use { input ->
    destino.outputStream().use { out ->
     val buf = ByteArray(16384)
     while (true) {
      val n = input.read(buf)
      if (n < 0) break
      out.write(buf, 0, n); done += n
      if (total > 0) progress((done * 100L / total).toInt().coerceIn(0, 100))
     }
    }
   }
   require(done > 0) { "Download vazio. Tente de novo." }
  } finally { c.disconnect() }
 }
}
