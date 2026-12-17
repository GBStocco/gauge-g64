@file:OptIn(ExperimentalMaterial3Api::class)
package br.com.gauge.wifi
import android.Manifest
import android.os.Bundle
import android.os.Build
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import io.github.itshedimisawi.vitro.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

/** Estado da verificação de Wi-Fi: só é "ok" quando o gauge responde ao handshake. */
data class WifiState(val ok:Boolean,val ssid:String?,val ip:String?,val signal:Int?,val version:String?,val freeBytes:Int?,val problem:String?,val hint:String?)

class Main:Base(){
 private val uiScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
 override fun onDestroy(){uiScope.cancel();super.onDestroy()}
 private var image by mutableStateOf<ByteArray?>(null)
 private var filename by mutableStateOf("")
 private var otaText by mutableStateOf("Conecte à rede Gauge-Setup e mantenha a conexão sem internet.")
 private var working by mutableStateOf(false)
 private var percent by mutableIntStateOf(-1)
 private var sentBytes by mutableLongStateOf(0L)
 private var totalBytes by mutableLongStateOf(0L)
 private var otaStage by mutableStateOf("")
 private var otaDone by mutableStateOf(false)
 private var otaVersionBefore by mutableStateOf<String?>(null)
 private var fileSha by mutableStateOf("")
 private var wifiState by mutableStateOf<WifiState?>(null)
 private var wifiChecking by mutableStateOf(false)
 private var previewPercent by mutableFloatStateOf(.6f)
 private val undoStack=mutableStateListOf<String>()
 private var savedProfiles by mutableStateOf(emptyList<SavedProfile>())
 private var deviceProfile by mutableStateOf<String?>(null)
 private var previousDeviceProfile by mutableStateOf<String?>(null)
 private var profileNameDialog by mutableStateOf(false)
 private var profileNameTitle by mutableStateOf("")
 private var profileNameInput by mutableStateOf("")
 private var profileNameError by mutableStateOf("")
 private var profileNameExcludeId by mutableStateOf<String?>(null)
 private var profileNameAction:((String)->Unit)?=null
 private var comparisonText by mutableStateOf<String?>(null)
 private val locationPermission=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()){granted->if(granted)refreshWifi()}
 private fun formatBytes(n:Long):String=if(n<1024)"$n B" else if(n<1024*1024)"%.0f KB".format(n/1024.0) else "%.1f MB".format(n/(1024.0*1024.0))
 private fun wifiNetwork(cm:android.net.ConnectivityManager):android.net.Network?=
  cm.allNetworks.firstOrNull{cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true}
 private fun gaugeNetwork(cm:android.net.ConnectivityManager):android.net.Network?=
  cm.allNetworks.firstOrNull{network->
   cm.getNetworkCapabilities(network)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)==true&&
    cm.getLinkProperties(network)?.linkAddresses?.any{it.address.hostAddress?.startsWith("192.168.4.")==true}==true
  }
 private fun persistProfiles(){
  getPreferences(0).edit().putString("named_profiles",ProfileStore.encode(savedProfiles)).apply()
 }
 private fun restoreProfiles(){
  try{
   savedProfiles=ProfileStore.decode(getPreferences(0).getString("named_profiles","[]")?:"[]")
  }catch(e:Exception){
   status="Os perfis locais estão inválidos. Exporte uma cópia antes de continuar."
   note(status)
  }
 }
 private fun requestProfileName(title:String,initial:String="",excludeId:String?=null,action:(String)->Unit){
  profileNameTitle=title;profileNameInput=initial;profileNameError=""
  profileNameExcludeId=excludeId;profileNameAction=action;profileNameDialog=true
 }
 private fun submitProfileName(){
  val name=profileNameInput.trim()
  if(name.isEmpty()){profileNameError="Informe um nome.";return}
  if(savedProfiles.any{it.id!=profileNameExcludeId&&it.name.equals(name,true)}){
   profileNameError="Já existe um perfil com esse nome.";return
  }
  profileNameDialog=false
  profileNameAction?.invoke(name)
  profileNameAction=null
 }
 private fun saveNamedProfile(name:String){
  if(!valid())return
  savedProfiles=savedProfiles+SavedProfile(UUID.randomUUID().toString(),name,pack(),System.currentTimeMillis())
  persistProfiles()
  status="Perfil \"$name\" salvo neste celular."
 }
 private fun recordUndo(){
  val current=pack()
  if(undoStack.lastOrNull()!=current)undoStack.add(current)
  if(undoStack.size>30)undoStack.removeAt(0)
 }
 private fun undo(){
  if(undoStack.isEmpty())return
  loadDraft(undoStack.removeAt(undoStack.lastIndex))
  status="Última alteração desfeita."
  show(false)
 }
 private fun loadNamedProfile(profile:SavedProfile){
  ask("Substituir o rascunho atual pelo perfil \"${profile.name}\"?"){
   recordUndo()
   load(profile.contents)
   page=0
   status="Perfil \"${profile.name}\" carregado no rascunho."
   show(false)
  }
 }
 private fun restorePreviousProfile(){
  val previous=previousDeviceProfile?:return
  ask("Carregar no rascunho o perfil anterior confirmado no Gauge? Ele não será enviado até você tocar em Enviar ao Gauge."){
   recordUndo()
   load(previous)
   page=0
   status="Perfil anterior carregado no rascunho. Envie ao Gauge para aplicá-lo."
   show(false)
  }
 }
 private fun updateNamedProfile(profile:SavedProfile){
  if(!valid())return
  ask("Substituir o conteúdo salvo de \"${profile.name}\" pelo rascunho atual?"){
   savedProfiles=savedProfiles.map{if(it.id==profile.id)it.copy(contents=pack(),updatedAt=System.currentTimeMillis()) else it}
   persistProfiles()
   status="Perfil \"${profile.name}\" atualizado."
  }
 }
 override fun onActivityResult(code:Int,result:Int,intent:Intent?){
  if(code==72&&result==RESULT_OK&&intent!=null)recordUndo()
  super.onActivityResult(code,result,intent)
 }
 /** Verifica de verdade a conexão: rede Wi-Fi ativa, IP na faixa 192.168.4.x e handshake GET /ota respondendo com o marcador do gauge. O SSID só aparece se a permissão de localização estiver concedida (exigência do Android 10+); sem ela, o handshake continua sendo a prova da conexão. */
 private suspend fun checkWifi():WifiState=withContext(Dispatchers.IO){
  try{
   val cm=getSystemService(android.net.ConnectivityManager::class.java)
   val wifi=gaugeNetwork(cm)?:wifiNetwork(cm)
    ?:return@withContext WifiState(false,null,null,null,null,null,"Sem Wi-Fi","Conecte o celular a uma rede Wi-Fi.")
   val wm=applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)
   val info=wm?.connectionInfo
   val ssid=info?.ssid?.trim('"')?.takeIf{it.isNotEmpty()&&it!="<unknown ssid>"}
   val signal=info?.rssi
   val ip=cm.getLinkProperties(wifi)?.linkAddresses?.firstOrNull{it.address.hostAddress?.startsWith("192.168.4.")==true}?.address?.hostAddress
   if(ip==null)return@withContext WifiState(false,ssid,null,signal,null,null,"Rede diferente da Gauge-Setup","Conecte à rede Gauge-Setup usando a senha da tela do gauge. O IP do celular precisa estar na faixa 192.168.4.x.")
   val gauge=try{
    Ota.probe{wifi.openConnection(java.net.URL(Ota.gaugeHost+"/ota")) as java.net.HttpURLConnection}
   }catch(e:IllegalArgumentException){
    return@withContext WifiState(false,ssid,ip,signal,null,null,e.message?:"Gauge não respondeu","Confira se o gauge está no modo Wi-Fi / Android.")
   }catch(e:Exception){
    return@withContext WifiState(false,ssid,ip,signal,null,null,"Gauge não respondeu","Confira se o gauge está no modo Wi-Fi / Android e tente de novo.")
   }
   WifiState(true,ssid,ip,signal,gauge.version,gauge.freeBytes,null,null)
  }catch(e:Exception){
   WifiState(false,null,null,null,null,null,"Não foi possível verificar","Confira a rede Wi-Fi e tente de novo.")
  }
 }
 private fun refreshWifi(){
  if(wifiChecking)return
  wifiChecking=true
  uiScope.launch{wifiState=checkWifi();wifiChecking=false}
 }
 private fun task(otaOperation:Boolean=false,f:suspend()->String){
   if(working)return
   working=true;percent=-1;otaText="Aguarde…";otaDone=false;otaStage="";sentBytes=0;totalBytes=0
   window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
   uiScope.launch{
    val result=try{withContext(Dispatchers.IO){f()}}catch(e:IllegalArgumentException){e.message?:"Arquivo incompatível"}catch(e:Exception){
     if(otaOperation)"Falha durante ${otaStage.ifEmpty{"a comunicação"}}. ${e.message?:"Sem resposta do Gauge."} Confira a alimentação e a rede antes de tentar novamente; não repita o envio sem verificar o visor."
     else "Sem confirmação. Confira o visor e a rede Wi-Fi antes de tentar novamente."
    }
    otaText=result;working=false;window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    if(otaOperation)getPreferences(0).edit().putString("ota_text",otaText).putString("ota_stage",otaStage).putBoolean("ota_done",otaDone).putString("ota_version_before",otaVersionBefore).apply()
   }
 }
 private var splashBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
 private val splashPicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
   if(uri!=null){
    task{
     val src=(contentResolver.openInputStream(uri)?:throw IllegalArgumentException("Não foi possível abrir essa imagem.")) .use{android.graphics.BitmapFactory.decodeStream(it)}
     require(src!=null){"Não foi possível ler essa imagem."}
     val side=minOf(src.width,src.height)
     val cropped=android.graphics.Bitmap.createBitmap(src,(src.width-side)/2,(src.height-side)/2,side,side)
     val scaled=android.graphics.Bitmap.createScaledBitmap(cropped,240,240,true)
     runOnUiThread{splashBitmap=scaled}
     "Imagem pronta. Confira a prévia redonda e envie ao Gauge."
    }
   }
 }
 private fun splashBytes(bmp:android.graphics.Bitmap):ByteArray{
  val out=ByteArray(Ota.splashBytes);var p=0
  for(y in 0 until 240)for(x in 0 until 240){
   val c=bmp.getPixel(x,y)
   val v=((c shr 16 and 0xf8) shl 8) or ((c shr 8 and 0xfc) shl 3) or (c and 0xf8 shr 3)
   out[p++]=(v and 0xff).toByte();out[p++]=(v shr 8).toByte()
  }
  return out
 }
 private fun sendSplash(clear:Boolean){
  if(busy||working)return
  busy=true;status=if(clear)"Restaurando abertura padrão…" else "Enviando imagem de abertura…"
  uiScope.launch{
   val result=try{withContext(Dispatchers.IO){
    val cm=getSystemService(android.net.ConnectivityManager::class.java)
    val wifi=gaugeNetwork(cm)?:throw IllegalArgumentException("Conecte ao Wi-Fi Gauge-Setup.")
    val openPath={path:String->wifi.openConnection(java.net.URL(Ota.gaugeHost+path)) as java.net.HttpURLConnection}
    if(clear)Ota.splashClear(openPath)
    else Ota.splash(openPath,splashBytes(splashBitmap?:throw IllegalArgumentException("Escolha uma imagem primeiro."))){p->runOnUiThread{status="Enviando imagem de abertura… $p%"}}
   }}catch(e:IllegalArgumentException){e.message?:"Imagem recusada."}catch(e:Exception){"Sem confirmação. Confira o visor do gauge e a rede Wi-Fi."}
   status=result;busy=false;show(false)
  }
 }
 private val filePicker=registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()){uri->
   if(uri!=null){
    image=null;filename="";fileSha=""
    task{
     val name=contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}?:"Firmware"
     val bytes=(contentResolver.openInputStream(uri)?:throw IllegalArgumentException("Não foi possível abrir esse arquivo.")) .use{Ota.image(it)}
     runOnUiThread{image=bytes;filename=name;fileSha=Ota.shortHash(bytes)}
     "Integridade conferida. Instale somente arquivos de origem confiável."
    }
   }
 }
 private var updateVersion by mutableStateOf<String?>(null)
 /** Busca a atualização de firmware mais recente, baixa, valida e guarda no celular para enviar depois pelo Wi-Fi do gauge. */
 private fun checkUpdate(){
  task{
   val release=Update.latest()?:throw IllegalArgumentException("Nenhuma atualização de firmware publicada ainda.")
   val installed=wifiState?.takeIf{it.ok}?.version
   if(installed!=null&&Update.compare(release.version,installed)<=0)
    return@task "O gauge já está na versão mais recente ($installed). Nada para baixar."
   val bytes=Update.download(release){p->runOnUiThread{percent=p}}
   java.io.File(filesDir,"firmware-cache.bin").writeBytes(bytes)
   getPreferences(0).edit().putString("update_file",release.fileName).putString("update_version",release.version).apply()
   runOnUiThread{image=bytes;filename=release.fileName;fileSha=Ota.shortHash(bytes);updateVersion=release.version}
   "Atualização ${release.version} baixada e conferida (${formatBytes(bytes.size.toLong())}). Conecte ao Wi-Fi Gauge-Setup e toque em Enviar firmware."+(if(installed!=null)" Versão instalada: $installed." else "")
  }
 }
 /** Recarrega o firmware baixado, se houver, para enviar sem precisar baixar de novo. */
 private fun restoreCachedUpdate(){
  try{
   val f=java.io.File(filesDir,"firmware-cache.bin")
   val name=getPreferences(0).getString("update_file",null)
   if(f.exists()&&name!=null){
    val bytes=Ota.image(f.inputStream())
    image=bytes;filename=name;fileSha=Ota.shortHash(bytes)
    updateVersion=getPreferences(0).getString("update_version",null)
   }
  }catch(e:Exception){/* cache inválido: ignora e deixa o usuário baixar de novo */}
 }
 private var appUpdateText by mutableStateOf("")
 private var appUpdateBusy by mutableStateOf(false)
 private fun appVersion():String=try{packageManager.getPackageInfo(packageName,0).versionName?:"?"}catch(e:Exception){"?"}
 /** Busca a atualização do app, baixa o APK, confere o pacote e abre a instalação do Android. */
 private fun checkAppUpdate(){
  if(appUpdateBusy)return
  appUpdateBusy=true;appUpdateText="Consultando atualizações…"
  uiScope.launch{
   try{
    val release=withContext(Dispatchers.IO){Update.latestApp()}
    if(release==null){appUpdateText="Nenhuma atualização do app publicada ainda. Você está na ${appVersion()}.";return@launch}
    if(Update.compare(release.version,appVersion())<=0){appUpdateText="Você já está na versão mais recente (${appVersion()}).";return@launch}
    appUpdateText="Baixando a versão ${release.version}…"
    val apk=java.io.File(cacheDir,"updates/Gauge-App-${release.version}.apk")
    withContext(Dispatchers.IO){Update.downloadToFile(release,apk){p->runOnUiThread{appUpdateText="Baixando a versão ${release.version}… $p%"}}}
    val info=packageManager.getPackageArchiveInfo(apk.absolutePath,0)
    require(info!=null&&info.packageName==packageName){"O arquivo baixado não é deste app. Instalação cancelada."}
    appUpdateText="Versão ${release.version} baixada. Confirme a instalação na tela do Android."
    if(!packageManager.canRequestPackageInstalls()){
     appUpdateText="Permita instalar apps por este app e toque em buscar de novo. O arquivo já está baixado."
     startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,android.net.Uri.parse("package:$packageName")))
     return@launch
    }
    val uri=androidx.core.content.FileProvider.getUriForFile(this@Main,"$packageName.fileprovider",apk)
    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
   }catch(e:IllegalArgumentException){appUpdateText=e.message?:"Não foi possível atualizar."}
   catch(e:Exception){appUpdateText="Sem confirmação. Confira a internet e tente de novo."}
   finally{appUpdateBusy=false}
  }
 }
 private var appNotice by mutableStateOf<String?>(null)
 private var fwNotice by mutableStateOf<String?>(null)
 /** Verificação silenciosa ao abrir o app: só avisa se houver versão nova do app ou do firmware. Sem internet (ex.: Wi-Fi do gauge) falha em silêncio. */
 private fun startupUpdateCheck(){
  uiScope.launch{
   try{
    val app=withContext(Dispatchers.IO){Update.latestApp()}
    if(app!=null&&Update.compare(app.version,appVersion())>0)appNotice=app.version
   }catch(e:Exception){}
   try{
    val fw=withContext(Dispatchers.IO){Update.latest()}
    val known=updateVersion
    if(fw!=null&&(known==null||Update.compare(fw.version,known)>0))fwNotice=fw.version
   }catch(e:Exception){}
  }
 }
 private fun sendFirmware(bin:ByteArray?){
  otaVersionBefore=wifiState?.version
  task(otaOperation=true){
   val cm=getSystemService(android.net.ConnectivityManager::class.java)
   val wifi=gaugeNetwork(cm)?:throw IllegalArgumentException("Conecte ao Wi-Fi Gauge-Setup.")
   sentBytes=0;totalBytes=bin?.size?.toLong()?:0
   val result=Ota.transfer({wifi.openConnection(java.net.URL(Ota.gaugeHost+"/ota")) as java.net.HttpURLConnection},bin,
    {p->runOnUiThread{percent=p}},
    {sent,total->runOnUiThread{sentBytes=sent;totalBytes=total}},
    {stage->runOnUiThread{otaStage=when(stage){Ota.Stage.UPLOADING->"Enviando…";Ota.Stage.VALIDATING->"Validando no ESP32…";Ota.Stage.DONE->"Gravação confirmada"}}})
   if(bin!=null)runOnUiThread{otaDone=true}
   result
  }
 }
 /** Cartão de status do Wi-Fi, sempre visível nas abas Gauge e Firmware. Verde só quando o gauge respondeu ao handshake; vermelho com o que falta fazer. */
 @Composable fun WifiStatusCard(){
   val w=wifiState
   val ok=w?.ok==true
   var expanded by remember{mutableStateOf(false)}
   // Compacto quando conectado; erro sempre expandido com a instrução.
   val showDetails=expanded||(w!=null&&!ok)
   Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surfaceContainer){
     Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
      Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
       Icon(if(ok)Icons.Rounded.Wifi else Icons.Rounded.WifiOff,null,tint=if(ok)MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error)
       Column(Modifier.weight(1f)){
        Text(if(ok)"Conectado à Gauge-Setup" else "Wi-Fi não confirmado",fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onSurface)
        if(ok&&w?.version!=null)Text("Gauge ${w.version}",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
       }
       if(wifiChecking)CircularProgressIndicator(Modifier.size(20.dp)) else TextButton(onClick={refreshWifi()},modifier=Modifier.height(48.dp)){Text("Verificar")}
       IconButton(onClick={expanded=!expanded},modifier=Modifier.size(48.dp)){
        Icon(if(showDetails)Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,if(showDetails)"Recolher detalhes" else "Mostrar detalhes")
       }
      }
      if(showDetails){
       if(w==null)Text("Toque em Verificar para confirmar a conexão com o gauge.",style=MaterialTheme.typography.bodyMedium)
       else{
        if(w.ssid!=null)Text("Rede: ${w.ssid}"+(w.signal?.let{" • sinal $it dBm"}?:""),style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        else Text("Nome da rede (SSID) não visível — o Android só mostra com a permissão de localização.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(w.ip!=null)Text("IP do celular: ${w.ip}",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(w.version!=null&&w.freeBytes!=null)Text("Gauge: ${w.version} • ${w.freeBytes/1024} KiB livres",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(w.problem!=null){Text(w.problem,fontWeight=FontWeight.SemiBold,color=MaterialTheme.colorScheme.error);if(w.hint!=null)Text(w.hint,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
       }
       if(w?.ssid==null&&android.os.Build.VERSION.SDK_INT<=32&&checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED)
       TextButton(onClick={locationPermission.launch(Manifest.permission.ACCESS_FINE_LOCATION)},modifier=Modifier.height(48.dp)){Text("Permitir localização para ver o SSID")}
      }
     }
   }
 }
 @Composable fun Firmware(){
   BackHandler(enabled=working){}
   Text("Na G5, instale a G6 uma vez por USB. Para as próximas versões, abra Wi-Fi / Android no manômetro e selecione aqui o arquivo OTA .bin.")
   WifiStatusCard()
   Surface(shape=RoundedCornerShape(26.dp),color=MaterialTheme.colorScheme.primaryContainer){
     Column(Modifier.padding(20.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
      Text(otaText,style=MaterialTheme.typography.titleMedium)
      if(working){
       if(percent<0)LinearProgressIndicator() else LinearProgressIndicator(progress={percent/100f})
       if(percent>=0)Text("Enviando • $percent% — ${formatBytes(sentBytes)} de ${formatBytes(totalBytes)}")
       if(otaStage.isNotEmpty())Text(otaStage,style=MaterialTheme.typography.bodyMedium)
      }
      if(!working&&!otaDone&&otaStage.isNotEmpty())Text("Última etapa confirmada: $otaStage",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
      if(otaDone){
       Text("✓ Enviado  ✓ Validado no ESP32  ✓ Gravado — reiniciando",fontWeight=FontWeight.SemiBold)
       Text("Confira a versão após o reinício. Se o gauge não reiniciar, confira o visor antes de tentar de novo — não repita o envio às cegas.",style=MaterialTheme.typography.bodyMedium)
       val currentVersion=wifiState?.takeIf{it.ok}?.version
       if(currentVersion!=null&&otaVersionBefore!=null){
        Text(if(currentVersion!=otaVersionBefore)"Nova versão detectada: $currentVersion (antes: $otaVersionBefore)." else "O Gauge ainda informa $currentVersion. Aguarde o reinício e confira o visor antes de repetir.",style=MaterialTheme.typography.bodyMedium)
       }
       Button(onClick={refreshWifi()},modifier=Modifier.height(48.dp)){Text("Consultar versão novamente")}
      }
     }
   }
   if(!working){
    tile(Icons.Rounded.Wifi,"Abrir Wi-Fi","Gauge-Setup"){startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))}
    tile(Icons.Rounded.Memory,"Consultar versão instalada","Toque para verificar a conexão"){refreshWifi()}
    tile(Icons.Rounded.CloudDownload,"Buscar atualização do firmware",updateVersion?.let{"Baixada: $it"}?:"Baixa a versão mais recente com internet"){checkUpdate()}
    tile(Icons.Rounded.Folder,"Selecionar firmware OTA",filename){filePicker.launch(arrayOf("*/*"))}
   }
   val bin=image
   if(bin!=null){
    Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainer){
     Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
      Text("Arquivo selecionado",fontWeight=FontWeight.Bold)
      Text(filename)
      Text("Tamanho: ${formatBytes(bin.size.toLong())}")
      Text("SHA-256: $fileSha…")
      Text(if(updateVersion!=null&&filename==getPreferences(0).getString("update_file",null))"Atualização $updateVersion baixada. Integridade conferida." else "Imagem OTA reconhecida e integridade conferida. A versão de destino não está disponível nos metadados lidos pelo app; confirme-a no Gauge após reiniciar.",style=MaterialTheme.typography.bodyMedium)
      val g=wifiState
      if(g?.ok==true&&g.freeBytes!=null){
       val free=g.freeBytes
       Text("Instalado no gauge: ${g.version} • ${free/1024} KiB livres")
       Text(if(bin.size<=free)"✓ O arquivo cabe no gauge." else "✗ Arquivo maior que o espaço livre no gauge.",color=if(bin.size<=free)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,fontWeight=FontWeight.SemiBold)
      }else Text("Versão instalada desconhecida — verifique a conexão Wi-Fi antes de enviar.")
     }
    }
   }
   Text("Mantenha o Gauge alimentado, o app aberto e o celular próximo até a confirmação.")
   val wifiOk=wifiState?.ok==true
   val hasSpace=bin!=null&&wifiState?.freeBytes?.let{bin.size<=it}==true
   Button(onClick={if(bin!=null)ask("Instalar $filename no Gauge?\n\nTamanho: ${formatBytes(bin.size.toLong())}\nSHA-256: $fileSha…\nVersão instalada: ${wifiState?.version?:"desconhecida"}\nEspaço livre: ${wifiState?.freeBytes?.let{"${it/1024} KiB"}?:"desconhecido"}\n\nA versão de destino não pôde ser lida do arquivo. O Gauge reiniciará após validar a gravação."){sendFirmware(bin)}},enabled=bin!=null&&!working&&!busy&&wifiOk&&hasSpace,modifier=Modifier.fillMaxWidth().height(56.dp)){Text("Enviar firmware")}
   if(bin!=null&&!wifiOk)Text("Envio bloqueado: confirme a conexão com a rede Gauge-Setup no cartão acima. O botão só libera quando o gauge responde ao handshake.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
   if(bin!=null&&wifiOk&&!hasSpace)Text("Envio bloqueado: o arquivo é maior que o espaço livre informado pelo Gauge.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodyMedium)
 }
 private var rev by mutableIntStateOf(0)
 private var tab by mutableIntStateOf(0)
 private var slot by mutableIntStateOf(0)
 private var sheet by mutableStateOf<String?>(null)
 private var settings by mutableStateOf(false)
 private var dockGlass by mutableStateOf(false)
 private var options=listOf<String>()
 private var selected=0
 private var choose:(Int)->Unit={}
 private var question by mutableStateOf<String?>(null)
 private var action:()->Unit={}
 override fun show(keep:Boolean){rev++;save()}
 private fun ask(s:String,f:()->Unit){action=f;question=s}
 private fun pick(s:String,o:List<String>,i:Int,f:(Int)->Unit){options=o;selected=i;choose=f;sheet=s}

 /** Avisos simples do validador de perfil: não bloqueiam o envio, só apontam configuração provavelmente errada. */
 private fun profileWarnings():List<String>{
  val warnings=mutableListOf<String>()
  try{
   val shift=data[0][5].toIntOrNull()?:0
   if(shift>0&&1900+100*shift>7500)warnings+="Shift light acima de 7500 rpm."
   val water=data[0][6].toIntOrNull()?:0
   if(water>0&&89+water>115)warnings+="Alerta de água acima de 115 °C."
   for(screen in 1..10){
    val r=data[screen]
    val ids=(0..2).map{r[2+it*7].toIntOrNull()}
    if(ids.filterNotNull().distinct().size<ids.filterNotNull().size)
     warnings+="Tela $screen repete o mesmo parâmetro em mais de uma posição."
    for(slot in 0..2){
     val k=2+slot*7
     val mode=r[k+5].toIntOrNull()?:0
     val limit=r[k+6].toFloatOrNull()
     val start=r[k+1].toFloatOrNull();val end=r[k+2].toFloatOrNull()
     if(mode!=0&&limit!=null&&start!=null&&end!=null&&(limit<start||limit>end))
      warnings+="Tela $screen: limite de alerta de ${names.getOrNull(r[k].toIntOrNull()?:-1)?:"parâmetro"} fora da escala visível."
    }
   }
  }catch(e:Exception){}
  return warnings
 }
 /** Perfis prontos: conjuntos de telas de fábrica reaproveitando as escalas padrão. Carregar só muda o rascunho. */
 private val presetProfiles=listOf(
  Triple("Rua","Uso diário, shift 6500 rpm","""G5 1 0 0 1 46 16 0 0 1
1 0 4 -1 3 0 0 0 0 5 -1 3 1 0 0 0 4 -1 3 2 2 0 0
1 0 0 0 8000 0 0 0 0 0 0 8000 1 2 0 0 13 0 240 2 0 0 0
1 0 7 0 200 0 0 0 0 8 0 200 1 0 0 0 7 0 200 2 2 0 0
1 0 11 40 120 0 0 0 0 10 0 150 1 0 0 0 15 -20 100 2 0 0 0
1 0 1 -20 60 0 0 0 0 2 -20 20 1 0 0 0 0 0 8000 2 0 0 0
1 0 12 10 16 0 0 0 0 12 10 16 1 1 0 0 12 10 16 2 2 0 0
1 1 11 40 120 1 0 0 0 12 10 16 2 0 0 0 13 0 240 3 0 0 0
1 1 4 -1 3 1 0 0 0 5 -1 3 2 0 0 0 0 0 8000 3 0 0 0
1 1 10 0 150 1 0 0 0 15 -20 100 2 0 0 0 11 40 120 3 0 0 0
1 1 1 -20 60 1 0 0 0 2 -20 20 2 0 0 0 7 0 200 3 0 0 0"""),
  Triple("Puxada","Turbo e giro primeiro, shift 6800 rpm, alerta de turbo","""G5 1 0 0 1 49 16 0 0 1
1 0 4 -1 3 0 0 1 2.2 5 -1 3 1 0 0 0 4 -1 3 2 2 0 0
1 0 0 0 8000 0 0 0 0 0 0 8000 1 2 0 0 13 0 240 2 0 0 0
1 0 7 0 200 0 0 0 0 8 0 200 1 0 0 0 7 0 200 2 2 0 0
1 1 4 -1 3 1 0 0 0 5 -1 3 2 0 0 0 0 0 8000 3 0 0 0
1 0 11 40 120 0 0 1 110 10 0 150 1 0 0 0 15 -20 100 2 0 0 0
1 0 1 -20 60 0 0 0 0 2 -20 20 1 0 0 0 0 0 8000 2 0 0 0
1 1 10 0 150 1 0 0 0 15 -20 100 2 0 0 0 11 40 120 3 0 0 0
1 1 1 -20 60 1 0 0 0 2 -20 20 2 0 0 0 7 0 200 3 0 0 0
1 1 11 40 120 1 0 0 0 12 10 16 2 0 0 0 13 0 240 3 0 0 0
1 0 12 10 16 0 0 0 0 12 10 16 1 1 0 0 12 10 16 2 2 0 0"""),
  Triple("Diagnóstico","Avanço, correção, rail e bateria primeiro","""G5 1 0 0 1 0 16 0 0 1
1 0 1 -20 60 0 0 0 0 2 -20 20 1 0 0 0 0 0 8000 2 0 0 0
1 0 7 0 200 0 0 0 0 8 0 200 1 0 0 0 7 0 200 2 2 0 0
1 0 12 10 16 0 0 0 0 12 10 16 1 1 0 0 12 10 16 2 2 0 0
1 0 11 40 120 0 0 0 0 10 0 150 1 0 0 0 15 -20 100 2 0 0 0
1 0 4 -1 3 0 0 0 0 5 -1 3 1 0 0 0 4 -1 3 2 2 0 0
1 0 0 0 8000 0 0 0 0 0 0 8000 1 2 0 0 13 0 240 2 0 0 0
1 1 1 -20 60 1 0 0 0 2 -20 20 2 0 0 0 7 0 200 3 0 0 0
1 1 10 0 150 1 0 0 0 15 -20 100 2 0 0 0 11 40 120 3 0 0 0
1 1 11 40 120 1 0 0 0 12 10 16 2 0 0 0 13 0 240 3 0 0 0
1 1 4 -1 3 1 0 0 0 5 -1 3 2 0 0 0 0 0 8000 3 0 0 0"""),
  Triple("Aquecimento","Só temperaturas, bateria e turbo visíveis","""G5 1 0 0 1 0 16 0 0 1
1 0 11 40 120 0 0 0 0 10 0 150 1 0 0 0 15 -20 100 2 0 0 0
1 1 11 40 120 1 0 0 0 12 10 16 2 0 0 0 13 0 240 3 0 0 0
1 0 12 10 16 0 0 0 0 12 10 16 1 1 0 0 12 10 16 2 2 0 0
1 0 4 -1 3 0 0 0 0 5 -1 3 1 0 0 0 4 -1 3 2 2 0 0
0 0 0 0 8000 0 0 0 0 0 0 8000 1 2 0 0 13 0 240 2 0 0 0
0 0 7 0 200 0 0 0 0 8 0 200 1 0 0 0 7 0 200 2 2 0 0
0 0 1 -20 60 0 0 0 0 2 -20 20 1 0 0 0 0 0 8000 2 0 0 0
0 1 4 -1 3 1 0 0 0 5 -1 3 2 0 0 0 0 0 8000 3 0 0 0
0 1 10 0 150 1 0 0 0 15 -20 100 2 0 0 0 11 40 120 3 0 0 0
0 1 1 -20 60 1 0 0 0 2 -20 20 2 0 0 0 7 0 200 3 0 0 0"""),
  Triple("Viagem","Velocidade, temperaturas e bateria, sem shift","""G5 1 0 0 1 0 16 0 0 1
1 0 0 0 8000 0 0 0 0 0 0 8000 1 2 0 0 13 0 240 2 0 0 0
1 0 11 40 120 0 0 0 0 10 0 150 1 0 0 0 15 -20 100 2 0 0 0
1 0 12 10 16 0 0 0 0 12 10 16 1 1 0 0 12 10 16 2 2 0 0
1 0 4 -1 3 0 0 0 0 5 -1 3 1 0 0 0 4 -1 3 2 2 0 0
1 1 11 40 120 1 0 0 0 12 10 16 2 0 0 0 13 0 240 3 0 0 0
1 0 7 0 200 0 0 0 0 8 0 200 1 0 0 0 7 0 200 2 2 0 0
0 0 1 -20 60 0 0 0 0 2 -20 20 1 0 0 0 0 0 8000 2 0 0 0
0 1 4 -1 3 1 0 0 0 5 -1 3 2 0 0 0 0 0 8000 3 0 0 0
0 1 10 0 150 1 0 0 0 15 -20 100 2 0 0 0 11 40 120 3 0 0 0
0 1 1 -20 60 1 0 0 0 2 -20 20 2 0 0 0 7 0 200 3 0 0 0""")
 )
 private fun loadPreset(name:String,contents:String){
  ask("Substituir o rascunho atual pelo perfil pronto \"$name\"? Ele não será enviado até você tocar em Enviar ao Gauge."){
   recordUndo()
   try{
    load(contents)
    page=0
    status="Perfil pronto \"$name\" carregado no rascunho."
   }catch(e:Exception){
    status="Perfil pronto inválido."
   }
   show(false)
  }
 }
 private fun confirmSendToGauge(){
  if(valid()){
   val warnings=profileWarnings()
   val warningText=if(warnings.isEmpty())"" else "\n\nAvisos:\n"+warnings.joinToString("\n"){"• $it"}
   ask("Gravar as dez telas e as preferências no Gauge conectado?\n\n${summarizeProfileChanges(deviceProfile,pack(),names.toList())}$warningText"){
   tab=1
   sync(true)
   }
  }
 }
 /** Troca de perfil com o gauge (ler/enviar as dez telas) via coroutines com o escopo da Activity, cancelado no onDestroy. Mesma lógica do sync() anterior, sem Thread crua. */
 private fun sync(send:Boolean){
   if(busy)return
   if(send){
    try{validate()}catch(e:Exception){
     android.app.AlertDialog.Builder(this).setMessage("Confira as escalas, os limites numéricos e mantenha uma tela visível. O início deve ser menor que o fim.").show()
     return
    }
   }
   val body=pack()
   busy=true
   status="Comunicando com o Gauge…"
   show(false)
   uiScope.launch{
    val result=runCatching{
     withContext(Dispatchers.IO){
      val cm=getSystemService(android.net.ConnectivityManager::class.java)
      val w=gaugeNetwork(cm)?:throw java.io.IOException("Conecte-se à rede Gauge-Setup.")
      val h=w.openConnection(java.net.URL(Ota.gaugeHost+"/g5")) as java.net.HttpURLConnection
      try{
       h.instanceFollowRedirects=false
       h.connectTimeout=4000
       h.readTimeout=5000
       h.setRequestProperty("X-Gauge","5")
       if(send){
        h.doOutput=true
        h.setRequestProperty("Content-Type","text/plain")
        h.outputStream.use{it.write(body.toByteArray(Charsets.UTF_8))}
       }
       h.inputStream.bufferedReader().use{it.readText()}
      }finally{
       h.disconnect()
      }
     }
    }
    result.onSuccess{r->
     try{
      if(send){
       if(r!="OK")throw IllegalArgumentException()
       previousDeviceProfile=deviceProfile
       getPreferences(0).edit().putString("previous_gauge_profile",previousDeviceProfile).apply()
       deviceProfile=body
       getPreferences(0).edit().putString("last_gauge_profile",body).apply()
       status="Salvo! Clique no encoder para reiniciar."
      }else{
       recordUndo()
       val oldDeviceProfile=deviceProfile
       load(r)
       deviceProfile=pack()
       if(oldDeviceProfile!=null&&oldDeviceProfile!=deviceProfile){
        previousDeviceProfile=oldDeviceProfile
        getPreferences(0).edit().putString("previous_gauge_profile",oldDeviceProfile).apply()
       }
       getPreferences(0).edit().putString("last_gauge_profile",deviceProfile).apply()
       status="Perfil lido do Gauge."
      }
     }catch(e:Exception){
      status="Resposta incompatível. Confira a firmware G5."
     }
     busy=false;show(false)
    }.onFailure{
     busy=false
     status="Sem confirmação. Conecte ao Gauge-Setup e mantenha a rede sem internet."
     show(false)
    }
   }
 }
 private var absoluteBlack by mutableStateOf(false)
 /** Tema do app: 0 automático (sistema), 1 claro, 2 escuro. O fundo do ícone acompanha o tema efetivo. */
 private var themeMode by mutableStateOf(0)
 private fun systemDark()=resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK==android.content.res.Configuration.UI_MODE_NIGHT_YES
 private fun effectiveDark()=when(themeMode){1->false;2->true;else->systemDark()}
 /** Ícone do launcher (fundo claro/escuro) pendente: trocar o activity-alias com o app aberto
  *  fecha e reabre o app, então a troca só é aplicada no onPause, ao sair do app. */
 private var pendingIconDark:Boolean?=null
 private fun iconDarkNow():Boolean{
  val dark=android.content.ComponentName(this,"br.com.gauge.wifi.MainDark")
  return when(packageManager.getComponentEnabledSetting(dark)){
   PackageManager.COMPONENT_ENABLED_STATE_ENABLED->true
   PackageManager.COMPONENT_ENABLED_STATE_DISABLED->false
   else->false // padrão do manifesto: MainLight ligado, MainDark desligado
  }
 }
 private fun applyIcon(){
  val want=effectiveDark()
  pendingIconDark=if(want==iconDarkNow())null else want
 }
 override fun onPause(){
  super.onPause()
  val want=pendingIconDark?:return
  pendingIconDark=null
  val pm=packageManager
  val light=android.content.ComponentName(this,"br.com.gauge.wifi.MainLight")
  val dark=android.content.ComponentName(this,"br.com.gauge.wifi.MainDark")
  pm.setComponentEnabledSetting(if(want)dark else light,PackageManager.COMPONENT_ENABLED_STATE_ENABLED,PackageManager.DONT_KILL_APP)
  pm.setComponentEnabledSetting(if(want)light else dark,PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP)
 }
 override fun onCreate(b:Bundle?){
 super.onCreate(b)
 val preferences=getPreferences(0)
 absoluteBlack=preferences.getBoolean("absolute_black",false)
 themeMode=preferences.getInt("theme_mode",0).coerceIn(0,2)
 dockGlass=preferences.getBoolean("dock_glass",false)
 applyIcon()
 deviceProfile=preferences.getString("last_gauge_profile",null)
 previousDeviceProfile=preferences.getString("previous_gauge_profile",null)
 otaText=preferences.getString("ota_text",otaText)?:otaText
 otaStage=preferences.getString("ota_stage","")?:""
 otaDone=preferences.getBoolean("ota_done",false)
 otaVersionBefore=preferences.getString("ota_version_before",null)
 restoreProfiles()
 restoreCachedUpdate()
 startupUpdateCheck()
 enableEdgeToEdge();setContent{
 val systemDark=isSystemInDarkTheme()
 val darkTheme=when(themeMode){1->false;2->true;else->systemDark}
 val dynamic=if(Build.VERSION.SDK_INT>=31)if(darkTheme)dynamicDarkColorScheme(this) else dynamicLightColorScheme(this) else null
 val fallback=if(darkTheme)darkColorScheme(primary=Color(0xffffc27a),onPrimary=Color(0xff402400),primaryContainer=Color(0xff62401d),onPrimaryContainer=Color(0xffffdfb8),secondary=Color(0xffd0bcff),onSecondary=Color(0xff36275d),secondaryContainer=Color(0xff4d3d73),onSecondaryContainer=Color(0xffe9ddff),tertiary=Color(0xffefb8cf),onTertiary=Color(0xff492536),background=Color(0xff12110f),surface=Color(0xff191714),surfaceContainer=Color(0xff211e1a),surfaceContainerHigh=Color(0xff2b2722),error=Color(0xffffb4ab),onError=Color(0xff690005))
 else lightColorScheme(primary=Color(0xff8b5000),onPrimary=Color.White,primaryContainer=Color(0xffffddb8),onPrimaryContainer=Color(0xff2d1600),secondary=Color(0xff65558f),onSecondary=Color.White,secondaryContainer=Color(0xffe9ddff),onSecondaryContainer=Color(0xff211247),tertiary=Color(0xff80546f),onTertiary=Color.White,background=Color(0xfffaf7f1),surface=Color(0xfffff9f2),surfaceContainer=Color(0xfff0ebe3),surfaceContainerHigh=Color(0xffe7e1d8),error=Color(0xffba1a1a),onError=Color.White)
 val base=dynamic?:fallback
 val scheme=if(darkTheme&&absoluteBlack)base.copy(background=Color.Black,surface=Color.Black,surfaceVariant=Color.Black,surfaceDim=Color.Black,surfaceContainerLowest=Color.Black,surfaceContainerLow=Color.Black,surfaceContainer=Color.Black,surfaceContainerHigh=Color.Black) else base
 SideEffect{val bars=androidx.core.view.WindowCompat.getInsetsController(window,window.decorView);bars.isAppearanceLightStatusBars=!darkTheme;bars.isAppearanceLightNavigationBars=!darkTheme}
 MaterialTheme(colorScheme=scheme){CompositionLocalProvider(LocalGlassDarkTheme provides darkTheme){
  var intro by remember{mutableStateOf(!Build.FINGERPRINT.contains("robolectric",true))}
  Box(Modifier.fillMaxSize()){
   Screen()
   AnimatedVisibility(intro,exit=fadeOut(tween(350))){IntroAnimation{intro=false}}
  }
 }}
 }}

 /** Abertura: arco com marcas de escala, ponteiro com leve ultrapassagem, brilho e nome subindo. Toque pula. */
 @Composable fun IntroAnimation(done:()->Unit){
  val p=remember{Animatable(0f)}
  val needle=remember{Animatable(0f)}
  LaunchedEffect(Unit){
   launch{needle.animateTo(0.62f,spring(dampingRatio=0.55f,stiffness=90f))}
   p.animateTo(1f,tween(1250,easing=FastOutSlowInEasing))
   kotlinx.coroutines.delay(450)
   done()
  }
  val colors=listOf(Color(0xff34a853),Color(0xff8cc63f),Color(0xfffbbc04),Color(0xfffa7b17),Color(0xffea4335))
  val glow=MaterialTheme.colorScheme.primary
  val tickColor=MaterialTheme.colorScheme.onSurfaceVariant
  val needleColor=MaterialTheme.colorScheme.onSurface
  val bgColor=MaterialTheme.colorScheme.background
  Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).clickable{done()},contentAlignment=Alignment.Center){
   Column(horizontalAlignment=Alignment.CenterHorizontally){
    Canvas(Modifier.size(190.dp).graphicsLayer{scaleX=0.92f+0.08f*p.value;scaleY=0.92f+0.08f*p.value}){
     val stroke=30f;val inset=stroke/2+16f
     val arcSize=androidx.compose.ui.geometry.Size(size.width-2*inset,size.height-2*inset)
     val topLeft=androidx.compose.ui.geometry.Offset(inset,inset)
     val cx=size.width/2;val cy=size.height/2
     // marcas de escala
     for(t in 0..10){
      val a=Math.toRadians((135f+t*27f).toDouble())
      val r1=size.width/2-inset+10f;val r0=r1-(if(t%5==0)16f else 10f)
      val vis=((p.value*11f)-t).coerceIn(0f,1f)
      if(vis>0f)drawLine(tickColor.copy(alpha=vis),
       androidx.compose.ui.geometry.Offset(cx+(r0*Math.cos(a)).toFloat(),cy+(r0*Math.sin(a)).toFloat()),
       androidx.compose.ui.geometry.Offset(cx+(r1*Math.cos(a)).toFloat(),cy+(r1*Math.sin(a)).toFloat()),
       strokeWidth=4f,cap=StrokeCap.Round)
     }
     // arco contínuo: 180 fatias de 1,5° com cor interpolada (degradê verde→vermelho), sem vãos
     fun lerpColor(a:Color,b:Color,t:Float)=Color(
      a.red+(b.red-a.red)*t,a.green+(b.green-a.green)*t,a.blue+(b.blue-a.blue)*t)
     val steps=180;val drawn=(p.value*steps).toInt()
     for(i in 0 until drawn){
      val t=i/(steps-1f);val pos=t*(colors.size-1);val idx=pos.toInt().coerceAtMost(colors.size-2)
      val c=lerpColor(colors[idx],colors[idx+1],pos-idx)
      drawArc(c,135f+i*1.5f,1.7f,false,topLeft,arcSize,style=Stroke(stroke,cap=if(i==0||i==drawn-1)StrokeCap.Round else StrokeCap.Butt))
     }
     val angle=Math.toRadians((135f+270f*needle.value).toDouble())
     val len=size.width/2-inset-16f
     drawLine(needleColor.copy(alpha=0.75f),androidx.compose.ui.geometry.Offset(cx,cy),
      androidx.compose.ui.geometry.Offset(cx+(len*Math.cos(angle)).toFloat(),cy+(len*Math.sin(angle)).toFloat()),
      strokeWidth=11f,cap=StrokeCap.Round)
     drawCircle(needleColor,17f,androidx.compose.ui.geometry.Offset(cx,cy))
     drawCircle(bgColor,6.5f,androidx.compose.ui.geometry.Offset(cx,cy))
    }
    Text("Gauge",style=MaterialTheme.typography.displaySmall,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onBackground,
     modifier=Modifier.padding(top=20.dp).graphicsLayer{alpha=((p.value-0.3f)/0.7f).coerceIn(0f,1f);translationY=(1f-p.value)*24f})
    Text("Wi-Fi OTA",style=MaterialTheme.typography.titleMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,
     modifier=Modifier.graphicsLayer{alpha=((p.value-0.5f)/0.5f).coerceIn(0f,1f);translationY=(1f-p.value)*16f})
   }
   Text("versão ${appVersion()}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant,
    modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=36.dp).graphicsLayer{alpha=p.value})
  }
 }
 @Composable fun title(s:String){Text(s,style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.primary,modifier=Modifier.padding(top=14.dp,bottom=2.dp))}
 @Composable fun card(content:@Composable ColumnScope.()->Unit){
  Surface(shape=RoundedCornerShape(24.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.5f)),modifier=Modifier.fillMaxWidth()){
   Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
  }
 }
 @Composable fun tile(icon:ImageVector,name:String,value:String="",click:()->Unit){
 Surface(onClick=click,shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.5f)),modifier=Modifier.fillMaxWidth().heightIn(min=60.dp)){
 Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
 Box(Modifier.size(40.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Icon(icon,null,tint=MaterialTheme.colorScheme.onPrimaryContainer,modifier=Modifier.size(21.dp))}
 Column(Modifier.weight(1f)){Text(name,fontWeight=FontWeight.SemiBold);if(value.isNotEmpty())Text(value,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
 Icon(Icons.Rounded.ChevronRight,null)
 }}}
 @Composable fun toggle(name:String,r:Array<String>,k:Int){
 Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable{recordUndo();r[k]=if(r[k]=="1")"0" else "1";show(true)}.padding(horizontal=18.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
 Text(name,Modifier.weight(1f));Switch(r[k]=="1",{recordUndo();r[k]=if(it)"1" else "0";show(true)})}}
 /** Preferência do app (não vai para o perfil G5): tema escuro com fundos e superfícies em preto puro. Salva em getPreferences, como "page" e "draft". */
 @Composable fun absoluteBlackToggle(){
 Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainer).clickable{absoluteBlack=!absoluteBlack;getPreferences(0).edit().putBoolean("absolute_black",absoluteBlack).apply()}.padding(horizontal=18.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
 Text("Preto absoluto",Modifier.weight(1f));Switch(absoluteBlack,{absoluteBlack=it;getPreferences(0).edit().putBoolean("absolute_black",absoluteBlack).apply()})}}
 @Composable fun option(icon:ImageVector,name:String,opts:List<String>,r:Array<String>,k:Int){
 tile(icon,name,opts[r[k].toInt()]){pick(name,opts,r[k].toInt()){recordUndo();r[k]=it.toString();show(true)}}}
 /** Seletor de cor com amostras de verdade: círculos tocáveis, degradê desenhado como gradiente. */
 @Composable fun colorPicker(name:String,labels:List<String>,swatches:List<Color?>,r:Array<String>,k:Int){
 val selected=r[k].toIntOrNull()?:0
 Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainerLow,border=androidx.compose.foundation.BorderStroke(1.dp,MaterialTheme.colorScheme.outlineVariant.copy(alpha=0.5f)),modifier=Modifier.fillMaxWidth()){
  Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
   Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(14.dp)){
    Box(Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),contentAlignment=Alignment.Center){Icon(Icons.Rounded.Palette,null,tint=MaterialTheme.colorScheme.onPrimaryContainer,modifier=Modifier.size(21.dp))}
    Column{Text(name,fontWeight=FontWeight.SemiBold);Text(labels.getOrElse(selected){""},style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
   }
   Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
    labels.forEachIndexed{i,label->
     val swatch=swatches.getOrNull(i)
     Box(Modifier.size(44.dp).clip(CircleShape)
      .then(if(swatch==null)Modifier.background(Brush.linearGradient(listOf(Color(0xff34a853),Color(0xfffbbc04),Color(0xfffa7b17),Color(0xffea4335)))) else Modifier.background(swatch))
      .border(if(i==selected)3.dp else 1.dp,if(i==selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,CircleShape)
      .clickable{if(i!=selected){recordUndo();r[k]=i.toString();show(true)}},
      contentAlignment=Alignment.Center){
      if(i==selected)Icon(Icons.Rounded.Check,label,tint=Color.White,modifier=Modifier.size(22.dp))
     }
    }
   }
  }
 }}
 @Composable fun number(name:String,r:Array<String>,k:Int,m:Modifier=Modifier){
 val current=r[k].toFloatOrNull()
 fun step(dir:Int){
  val v=current?:return
  val size=when{kotlin.math.abs(v)>=1000f->100f;kotlin.math.abs(v)>=100f->10f;kotlin.math.abs(v)>=10f->1f;else->0.1f}
  val next=v+dir*size
  recordUndo()
  r[k]=if(next==next.toInt().toFloat())next.toInt().toString() else "%.1f".format(java.util.Locale.US,next)
  show(true)
 }
 Row(m,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(2.dp)){
  IconButton(onClick={step(-1)},enabled=current!=null,modifier=Modifier.size(40.dp)){Icon(Icons.Rounded.Remove,"Diminuir $name")}
  OutlinedTextField(r[k],{val value=it.replace(',','.');if(value.matches(Regex("[-+]?[0-9]*(\\.[0-9]*)?"))){recordUndo();r[k]=value;show(true)}},Modifier.weight(1f),label={Text(name)},singleLine=true,shape=RoundedCornerShape(18.dp),isError=current==null,supportingText=if(current==null)({ Text("Número inválido") }) else null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
  IconButton(onClick={step(1)},enabled=current!=null,modifier=Modifier.size(40.dp)){Icon(Icons.Rounded.Add,"Aumentar $name")}
 }}
 @Composable fun segments(labels:List<String>,idx:Int,f:(Int)->Unit){
 Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){labels.forEachIndexed{i,s->
 Surface(onClick={f(i)},modifier=Modifier.weight(1f).height(48.dp),shape=RoundedCornerShape(percent=50),color=if(i==idx)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainer,contentColor=if(i==idx)MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface){Box(contentAlignment=Alignment.Center){Text(s)}}
 }}}
 @Composable fun Editor(version:Int){
 val r=row();var tri by remember(page){mutableStateOf(r[1]=="1")}
 tile(Icons.Rounded.Dashboard,"Tela ${page+1} de 10",names[r[2].toInt()]+if(r[0]=="0")" · Oculta" else ""){pick("Escolher tela",(1..10).map{"$it   "+names[data[it][2].toInt()]+if(data[it][0]=="0")" · Oculta" else ""},page){page=it.coerceIn(0,9);slot=0}}
 Surface(shape=RoundedCornerShape(36.dp),color=MaterialTheme.colorScheme.surfaceContainer){
 Column(Modifier.fillMaxWidth().padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(10.dp)){
 // Prévia em círculo com aro, igual ao gauge físico: dentro do círculo é sempre preto.
 Box(Modifier.size(238.dp).clip(CircleShape).background(Color(0xff2b2e33)).border(2.dp,MaterialTheme.colorScheme.outlineVariant,CircleShape),contentAlignment=Alignment.Center){
  Box(Modifier.size(222.dp).clip(CircleShape).background(Color.Black),contentAlignment=Alignment.Center){
   AndroidView(factory={Dial().apply{previewPercent=this@Main.previewPercent;triMode=tri}},modifier=Modifier.size(222.dp).clip(CircleShape),update={it.previewPercent=previewPercent;it.triMode=tri;it.invalidate()})
  }
 }
 Text("Prévia simulada — não é leitura ao vivo",color=MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelMedium)
 }}
 Text("Valor de exemplo: ${(previewPercent*100).toInt()}% da escala")
 Slider(value=previewPercent,onValueChange={previewPercent=it},valueRange=0f..1f,steps=9)
 val previewK=2+slot*7
 val sampleMin=r[previewK+1].toFloatOrNull()?:0f
 val sampleMax=r[previewK+2].toFloatOrNull()?:0f
 val sample=sampleMin+(sampleMax-sampleMin)*previewPercent
 val alertMode=r[previewK+5].toIntOrNull()?:0
 val alertLimit=r[previewK+6].toFloatOrNull()
 val alertTriggered=when(alertMode){1->alertLimit!=null&&sample>=alertLimit;2->alertLimit!=null&&sample<=alertLimit;else->false}
 Text("Amostra de ${names[r[previewK].toInt()]}: %.1f %s · Alerta %s".format(sample,units[r[previewK].toInt()],if(alertTriggered)"acionado" else "inativo"),color=if(alertTriggered)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
 segments(listOf("Arco","Triplo em Y"),if(tri)1 else 0){recordUndo();r[1]=it.toString();tri=it==1;slot=0;show(true)}
 title("Editar posição")
 segments(if(tri)listOf("Esquerda","Direita","Inferior")else listOf("Principal","Esquerda","Direita"),slot){slot=it}
 key(slot,tri){val k=2+slot*7;val id=r[k].toInt()
 tile(Icons.Rounded.Speed,"Parâmetro",names[id]+" · "+units[id]){pick("Parâmetro",names.toList(),id){if(it!=id){recordUndo();r[k]=it.toString();val l=limits[it].split("/");r[k+1]=l[0];r[k+2]=l[1];r[k+5]="0";show(true)}}}
 option(Icons.Rounded.Timeline,"Leitura",listOf("Atual","Mínima","Máxima"),r,k+4)
 if(tri||slot==0){
 title("Escala em "+units[id])
 Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){number("Início",r,k+1,Modifier.weight(1f));number("Fim",r,k+2,Modifier.weight(1f))}
 if((r[k+1].toFloatOrNull()?:0f)>=(r[k+2].toFloatOrNull()?:0f))Text("O fim deve ser maior que o início.",color=MaterialTheme.colorScheme.error)
 }
 colorPicker("Cor",listOf("Degradê","Ciano","Âmbar","Azul","Verde","Violeta"),listOf(null,Color(0xff00eeee),Color(0xffffaf32),Color(0xff398aff),Color(0xff56ed82),Color(0xffba89ff)),r,k+3)
 option(Icons.Rounded.Notifications,"Alerta",listOf("Desligado","Acima ou igual","Abaixo ou igual"),r,k+5)
 if(r[k+5]!="0")number("Limite em "+units[id],r,k+6,Modifier.fillMaxWidth())
 }
 title("Organização")
 toggle("Mostrar esta tela",r,0)
 tile(Icons.Rounded.SwapVert,"Mover para outra posição","Posição ${page+1}"){pick("Nova posição",(1..10).map{"Posição $it"},page){dest->
 if(dest!=page){
  recordUndo()
  val old=row();val step=if(dest>page)1 else -1;while(page!=dest){data[page+1]=data[page+1+step];page+=step};data[page+1]=old
  show(true)
 }}}
 val warnings=profileWarnings()
 if(warnings.isNotEmpty()){
  Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.errorContainer,modifier=Modifier.fillMaxWidth()){
   Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
    Text("Confira antes de enviar",fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onErrorContainer)
    warnings.forEach{Text("• $it",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onErrorContainer)}
   }
  }
 }
 }
 @Composable fun Device(version:Int){
 Text(status,style=MaterialTheme.typography.titleMedium)
 WifiStatusCard()
 Text("No manômetro, abra Wi-Fi / Android. Conecte o celular à rede Gauge-Setup usando a senha da tela. Mantenha a conexão sem internet.")
 tile(Icons.Rounded.Wifi,"Abrir redes Wi-Fi","Gauge-Setup"){startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))}
 tile(Icons.Rounded.Download,"Ler do Gauge","Carregar as dez telas do Gauge"){ask("Substituir o rascunho pelo perfil do manômetro?"){sync(false)}}
 title("Preferências do manômetro")
 val h=data[0];toggle("Abertura DS",h,1);toggle("Espelhar HUD",h,3);toggle("Suavizar movimentos",h,4)
 option(Icons.Rounded.ScreenRotation,"Rotação",listOf("0°","90°","180°","270°"),h,2)
 colorPicker("Cor de destaque",listOf("Ciano","Verde","Âmbar","Violeta"),listOf(Color(0xff00eeee),Color(0xff56ed82),Color(0xffffaf32),Color(0xffba89ff)),h,7)
 option(Icons.Rounded.Speed,"Shift light",listOf("Desligado")+(1..51).map{"${1900+100*it} rpm"},h,5)
 option(Icons.Rounded.Thermostat,"Alerta de água",listOf("Desligado")+(1..41).map{"${89+it} °C"},h,6)
 toggle("DTC com borda vermelha",h,8)
 toggle("Shift em tela cheia",h,9)
 Text("A cor de destaque muda a cor do mostrador no gauge e exige a firmware com suporte ao tema — envie a atualização OTA mais recente antes de usá-la.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 title("Imagem de abertura")
 Text("Foto ou logo que aparece em tela cheia quando o gauge liga, no lugar da abertura DS. A imagem é cortada em quadrado pelo centro e reduzida para 240×240; as bordas fora do círculo não aparecem. Exige a firmware com suporte à abertura personalizada e a opção Abertura DS ligada.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 val bmp=splashBitmap
 if(bmp!=null){
  // Prévia animada igual ao gauge: tela preta, imagem aparece, fica ~1,2 s e some. Repete.
  val bootAlpha=remember(bmp){Animatable(0f)}
  LaunchedEffect(bmp){
   while(true){
    bootAlpha.snapTo(0f);kotlinx.coroutines.delay(450)
    bootAlpha.animateTo(1f,tween(250))
    kotlinx.coroutines.delay(1200)
    bootAlpha.animateTo(0f,tween(250))
   }
  }
  Column(Modifier.fillMaxWidth(),horizontalAlignment=Alignment.CenterHorizontally){
   Box(Modifier.size(196.dp).clip(CircleShape).background(Color(0xff111318)),contentAlignment=Alignment.Center){
    Box(Modifier.size(180.dp).clip(CircleShape).background(Color.Black),contentAlignment=Alignment.Center){
     Image(bmp.asImageBitmap(),"Prévia animada da imagem de abertura",
      Modifier.size(180.dp).graphicsLayer{alpha=bootAlpha.value;val sc=0.96f+0.04f*bootAlpha.value;scaleX=sc;scaleY=sc})
    }
   }
   Text("Prévia animada de como fica ao ligar o gauge",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(top=6.dp))
  }
 }
 Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
  Button(onClick={splashPicker.launch(arrayOf("image/*"))},enabled=!busy&&!working,modifier=Modifier.weight(1f).height(52.dp)){Text("Escolher imagem")}
  Button(onClick={ask("Enviar esta imagem como abertura do Gauge? Ela substitui a imagem personalizada anterior."){sendSplash(false)}},enabled=bmp!=null&&!busy&&!working&&wifiState?.ok==true,modifier=Modifier.weight(1f).height(52.dp)){Text("Enviar ao Gauge")}
 }
 if(bmp!=null&&wifiState?.ok!=true)Text("Para enviar, conecte ao Wi-Fi Gauge-Setup e confira o cartão de status acima.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 TextButton(onClick={ask("Voltar à abertura padrão (DS) e apagar a imagem personalizada do Gauge?"){sendSplash(true)}},enabled=!busy&&!working&&wifiState?.ok==true){Text("Voltar à abertura padrão")}
 }
 @Composable fun Profiles(){
 Text("Salve perfis com nomes para alternar entre configurações. O formato de exportação G5 continua compatível.")
 title("Perfis prontos")
 Text("Conjuntos de telas prontos para carregar no rascunho. Nada é enviado ao gauge até você tocar em Enviar.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 presetProfiles.forEach{(name,description,contents)->
  tile(Icons.Rounded.AutoAwesome,name,description){loadPreset(name,contents)}
 }
 title("Meus perfis")
 if(previousDeviceProfile!=null)tile(Icons.Rounded.RestartAlt,"Carregar perfil anterior","Volta ao rascunho; não envia automaticamente"){restorePreviousProfile()}
 tile(Icons.Rounded.Save,"Salvar rascunho como perfil"){if(valid())requestProfileName("Salvar perfil"){name->saveNamedProfile(name)}}
 if(savedProfiles.isEmpty())Text("Nenhum perfil nomeado salvo ainda.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 savedProfiles.forEach{profile->
  Surface(shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.surfaceContainer){
   Column(Modifier.fillMaxWidth().padding(16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
    Text(profile.name,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
    Text("Atualizado em "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(profile.updatedAt)),style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
     TextButton(onClick={loadNamedProfile(profile)}){Text("Carregar")}
     TextButton(onClick={requestProfileName("Renomear perfil",profile.name,profile.id){name->
      savedProfiles=savedProfiles.map{if(it.id==profile.id)it.copy(name=name,updatedAt=System.currentTimeMillis()) else it}
      persistProfiles()
     }}){Text("Renomear")}
     TextButton(onClick={comparisonText=summarizeProfileChanges(profile.contents,pack(),names.toList())}){Text("Comparar")}
    }
    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
     TextButton(onClick={updateNamedProfile(profile)}){Text("Atualizar")}
     TextButton(onClick={requestProfileName("Duplicar perfil","${profile.name} cópia"){name->
      savedProfiles=savedProfiles+profile.copy(id=UUID.randomUUID().toString(),name=name,updatedAt=System.currentTimeMillis())
      persistProfiles()
     }}){Text("Duplicar")}
     TextButton(onClick={ask("Excluir o perfil \"${profile.name}\"?"){savedProfiles=savedProfiles.filterNot{it.id==profile.id};persistProfiles()}}){Text("Excluir")}
    }
   }
  }
 }
 tile(Icons.Rounded.FileUpload,"Exportar perfil"){if(valid())startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").putExtra(Intent.EXTRA_TITLE,"Gauge.txt"),71)}
 tile(Icons.Rounded.FileDownload,"Importar perfil"){ask("Substituir o rascunho por um arquivo?"){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("text/plain"),72)}}
 tile(Icons.Rounded.RestartAlt,"Restaurar padrão","Somente no celular"){ask("Restaurar as dez telas de fábrica no rascunho?"){recordUndo();load(read(assets.open("default.txt")));page=0;status="Padrão restaurado no celular.";show(false)}}
 }
 fun valid():Boolean=try{validate();true}catch(e:Exception){note("Confira as escalas e os limites. Mantenha ao menos uma tela visível.");false}
 @Composable fun Screen(){
 val v=rev
 val backdrop=rememberGlassBackdrop()
 LaunchedEffect(tab){if(tab==1||tab==3)refreshWifi()}
 val heading=sheet
 if(heading!=null){
   BackHandler { sheet=null }
   Scaffold(topBar={TopAppBar(title={Text(heading)},navigationIcon={IconButton(onClick={sheet=null}){Icon(Icons.Rounded.Close,"Fechar")}})}){pad->
     Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
       options.forEachIndexed{i,t->
         Surface(onClick={if(sheet==heading){sheet=null;choose(i);show(true)}},shape=RoundedCornerShape(18.dp),color=if(i==selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainer){
           Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
             RadioButton(i==selected,null);Text(t)
           }
         }
       }
     }
   }
   return
 }
 if(settings){
   BackHandler { settings=false }
   Scaffold(topBar={TopAppBar(title={Text("Configurações",fontWeight=FontWeight.Bold)},navigationIcon={IconButton(onClick={settings=false}){Icon(Icons.Rounded.ArrowBack,"Voltar")}})}){pad->
     Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
       Text("Configurações do app",style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
       Text("Valem só para este celular. As opções do manômetro (ESP32) ficam na aba Gauge e são enviadas ao enviar o perfil.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
       title("Aparência")
       card{
        Text("Tema do app",fontWeight=FontWeight.SemiBold)
        segments(listOf("Automático","Claro","Escuro"),themeMode){themeMode=it;getPreferences(0).edit().putInt("theme_mode",it).apply();applyIcon()}
        Text("Automático segue o tema do celular. O fundo do ícone muda junto: branco no tema claro, escuro no tema escuro.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        absoluteBlackToggle()
        Text("Preto absoluto: fundo preto puro no tema escuro. O tema claro não muda.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
       }
       title("Dock")
       card{
        segments(listOf("Sólida","Glass"),if(dockGlass)1 else 0){dockGlass=it==1;getPreferences(0).edit().putBoolean("dock_glass",dockGlass).apply()}
        Text("Glass vira vidro de verdade, com desfoque e refração do conteúdo que passa por trás ao rolar a tela.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
       }
       title("Atualizações")
       card{
        Text("Versão instalada: ${appVersion()}",fontWeight=FontWeight.SemiBold)
        Text("Ao abrir, o app verifica sozinho se há versão nova dele e do firmware, e avisa aqui na tela inicial. A instalação é confirmada por você e mantém perfis e configurações.",style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Button(onClick={checkAppUpdate()},enabled=!appUpdateBusy,modifier=Modifier.fillMaxWidth().height(48.dp)){if(appUpdateBusy)CircularProgressIndicator(Modifier.size(20.dp)) else Text("Buscar atualização do app")}
        if(appUpdateText.isNotEmpty())Text(appUpdateText,style=MaterialTheme.typography.bodyMedium)
       }
     }
   }
   return
 }
 val tabs=listOf("Painel","Gauge","Perfis","Firmware");val icons=listOf(Icons.Rounded.Dashboard,Icons.Rounded.Wifi,Icons.Rounded.Folder,Icons.Rounded.Memory)
 Scaffold(topBar={TopAppBar(title={Text("Gauge Wi-Fi",fontWeight=FontWeight.Bold)},actions={
 IconButton(onClick={undo()},enabled=undoStack.isNotEmpty()){Icon(Icons.Rounded.Undo,"Desfazer última alteração")}
 IconButton(onClick={settings=true}){Icon(Icons.Rounded.Settings,"Configurações do app")}
 FilledTonalButton(enabled=!working,onClick={tab=1},modifier=Modifier.height(48.dp)){Icon(Icons.Rounded.Wifi,null);Text("  Wi-Fi")}
 })}) {pad->
 Box(Modifier.fillMaxSize()){
 val i=tab;key(i,page){
 Column(Modifier.padding(pad).fillMaxSize().glassBackdrop(backdrop).background(MaterialTheme.colorScheme.background).verticalScroll(rememberScrollState()).padding(start=18.dp,end=18.dp,top=10.dp,bottom=96.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
 Text(listOf("Meu painel","Conexão e ajustes","Meus perfis","Firmware")[i],style=MaterialTheme.typography.headlineLarge,fontWeight=FontWeight.Bold)
 Text(listOf("Monte as dez telas do manômetro","Conecte e ajuste o gauge","Guarde e troque conjuntos de telas","Atualize o gauge sem cabo")[i],style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
 appNotice?.let{ver->
  Surface(onClick={appNotice=null;settings=true},shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.primaryContainer,modifier=Modifier.fillMaxWidth()){
   Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
    Icon(Icons.Rounded.CloudDownload,null,tint=MaterialTheme.colorScheme.primary)
    Column(Modifier.weight(1f)){Text("Nova versão do app: $ver",fontWeight=FontWeight.Bold);Text("Toque para atualizar",style=MaterialTheme.typography.bodyMedium)}
    Icon(Icons.Rounded.ChevronRight,null)
   }}}
 fwNotice?.let{ver->
  if(i!=3)Surface(onClick={fwNotice=null;tab=3},shape=RoundedCornerShape(20.dp),color=MaterialTheme.colorScheme.secondaryContainer,modifier=Modifier.fillMaxWidth()){
   Row(Modifier.padding(16.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
    Icon(Icons.Rounded.Memory,null,tint=MaterialTheme.colorScheme.secondary)
    Column(Modifier.weight(1f)){Text("Novo firmware: $ver",fontWeight=FontWeight.Bold);Text("Toque para baixar e enviar ao gauge",style=MaterialTheme.typography.bodyMedium)}
    Icon(Icons.Rounded.ChevronRight,null)
   }}}
 AnimatedContent(i,transitionSpec={fadeIn(tween(220))+slideInHorizontally(tween(220)){it/8} togetherWith fadeOut(tween(160))},label="aba"){aba->
  Column(verticalArrangement=Arrangement.spacedBy(10.dp)){
   when(aba){0->Editor(v);1->Device(v);2->Profiles();else->Firmware()}
  }
 }
 }}
 Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal=12.dp,vertical=6.dp),contentAlignment=Alignment.Center){
  Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp),verticalAlignment=Alignment.CenterVertically){
   Box(Modifier.weight(1f).then(if(dockGlass)Modifier.glassEffect(backdrop,Glass.Regular.interactive()) else Modifier.shadow(8.dp,RoundedCornerShape(percent=50)).background(MaterialTheme.colorScheme.surfaceContainerHigh,RoundedCornerShape(percent=50)))){
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal=6.dp),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
     tabs.forEachIndexed{i,t->
      val sel=tab==i
      val pill by animateColorAsState(if(sel)MaterialTheme.colorScheme.secondaryContainer.copy(alpha=if(dockGlass)0.85f else 1f) else Color.Transparent,tween(250),label="dock")
      Surface(onClick={if(!working)tab=i},modifier=Modifier.widthIn(min=48.dp).heightIn(min=48.dp),shape=RoundedCornerShape(percent=50),color=pill,contentColor=if(sel)MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant){
       Row(Modifier.padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        Icon(icons[i],t,Modifier.size(22.dp))
        if(sel)Text(t,style=MaterialTheme.typography.labelMedium,fontWeight=FontWeight.Bold)
       }
      }
     }
    }
   }
   if(tab!=3){
    // Indicador de alterações não enviadas: rascunho diferente do último perfil lido/enviado,
    // ou qualquer edição desde a abertura quando ainda não há referência do gauge.
    val hasUnsent=rev.let{deviceProfile?.let{it.trim()!=pack().trim()}?:undoStack.isNotEmpty()}
    val sendLabel=if(hasUnsent)"Enviar ao Gauge, há alterações não enviadas" else "Enviar ao Gauge"
    Box{
     if(dockGlass){
      Box(Modifier.size(52.dp).glassEffect(backdrop,Glass.Regular.tint(MaterialTheme.colorScheme.primary).interactive(),CircleShape).clickable(enabled=!busy&&!working){confirmSendToGauge()},contentAlignment=Alignment.Center){
       if(busy)CircularProgressIndicator(Modifier.size(22.dp),color=MaterialTheme.colorScheme.onPrimary)else Icon(Icons.Rounded.Send,sendLabel,tint=MaterialTheme.colorScheme.onPrimary)
      }
     }else FloatingActionButton(
      onClick={if(!busy&&!working)confirmSendToGauge()},
      modifier=Modifier.size(52.dp),
      shape=CircleShape,
      containerColor=MaterialTheme.colorScheme.primary,
      contentColor=MaterialTheme.colorScheme.onPrimary
     ){if(busy)CircularProgressIndicator(Modifier.size(22.dp),color=MaterialTheme.colorScheme.onPrimary)else Icon(Icons.Rounded.Send,sendLabel)}
     if(hasUnsent&&!busy)Box(Modifier.align(Alignment.TopEnd).size(15.dp).clip(CircleShape).background(MaterialTheme.colorScheme.error).border(2.dp,MaterialTheme.colorScheme.background,CircleShape))
    }
   }
  }
 }
 }
}
 question?.let{AlertDialog(onDismissRequest={question=null},title={Text("Confirmar")},text={Text(it)},confirmButton={Button(onClick={question=null;action()}){Text("Continuar")}},dismissButton={TextButton(onClick={question=null}){Text("Cancelar")}})}
 comparisonText?.let{diff->AlertDialog(
  onDismissRequest={comparisonText=null},
  title={Text("Diferenças em relação ao rascunho")},
  text={Column(Modifier.heightIn(max=420.dp).verticalScroll(rememberScrollState())){Text(diff)}},
  confirmButton={TextButton(onClick={comparisonText=null}){Text("Fechar")}}
 )}
 if(profileNameDialog)AlertDialog(
  onDismissRequest={profileNameDialog=false;profileNameAction=null},
  title={Text(profileNameTitle)},
  text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
   OutlinedTextField(profileNameInput,{profileNameInput=it;profileNameError=""},label={Text("Nome")},singleLine=true,isError=profileNameError.isNotEmpty())
   if(profileNameError.isNotEmpty())Text(profileNameError,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
  }},
  confirmButton={Button(onClick={submitProfileName()},enabled=profileNameInput.isNotBlank()){Text("Salvar")}},
  dismissButton={TextButton(onClick={profileNameDialog=false;profileNameAction=null}){Text("Cancelar")}}
 )
 }
}
