package com.example.pdfmanager

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.*
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

class BotService : Service() {
 companion object {
  const val PREFS="pdfbot_private"; const val START="BOT_START"; const val STOP="BOT_STOP"; const val PROCESS="BOT_PROCESS_NOW"
  private const val CH="pdfbot_status"; private const val ID=7310
 }
 private val stopped=AtomicBoolean(false)
 @Volatile private var poller:Thread?=null
 @Volatile private var worker:Thread?=null
 private lateinit var token:String
 private lateinit var channel:String
 private var admin=0L
 private val api get()="https://api.telegram.org/bot$token/"

 override fun onCreate(){ super.onCreate(); createChannel() }
 override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
  if(intent?.action==STOP){ stopped.set(true); worker?.interrupt(); poller?.interrupt(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
  val processImmediately=intent?.action==PROCESS
  if(poller?.isAlive==true){if(processImmediately)startProcessingWorker();return START_NOT_STICKY}
  val p=getSharedPreferences(PREFS,MODE_PRIVATE)
  token=p.getString("token","")?: ""; channel=p.getString("channel","")?: ""; admin=p.getString("admin","0")?.toLongOrNull()?:0L
  if(token.isBlank()||channel.isBlank()||admin==0L||p.getString("folder_uri",null).isNullOrBlank()){ stopSelf(); return START_NOT_STICKY }
  stopped.set(false); foreground("Conectando con Telegram…")
  poller=Thread { pollLoop() }.apply { name="TelegramPolling"; start() }
  if(processImmediately)startProcessingWorker()
  return START_STICKY
 }

 private fun pollLoop(){
  try {
   val me=callObject("getMe",JSONObject()).getJSONObject("result")
    val botUsername = me.optString("username")
    sendMessage(admin.toString(),"🤖 PDF Bot conectado como @$botUsername. Usa /start.")
   val old=call("getUpdates",JSONObject().put("offset",-1).put("timeout",1))
   var offset=if(old.length()>0) old.getJSONObject(old.length()-1).optLong("update_id")+1 else 0L
   while(!stopped.get()){
    try{
     val updates=call("getUpdates",JSONObject().put("offset",offset).put("timeout",25).put("allowed_updates",JSONArray().put("message").put("channel_post")),35000)
     for(i in 0 until updates.length()){
      val u=updates.getJSONObject(i); offset=u.optLong("update_id")+1
      val post=u.optJSONObject("channel_post")
      if(post!=null){
       val chat=post.optJSONObject("chat")
       val chatId=chat?.optLong("id")?:0L
       val title=chat?.optString("title","Canal")?:"Canal"
       if(chatId!=0L) adminMessage("🔎 Canal detectado: $title\\nID real: $chatId")
       continue
      }
      val m=u.optJSONObject("message")?:continue
      val from=m.optJSONObject("from")?:continue
      val txt=m.optString("text","")
      if(from.optLong("id")==admin && txt.startsWith("/")) command(txt)
     }
    }catch(e:InterruptedException){break}catch(e:Exception){notifyStatus("Error de conexión; reintentando…");Thread.sleep(5000)}
   }
  }catch(e:Exception){ adminMessage("❌ No se pudo conectar con Telegram: ${e.message?: "error"}"); notifyStatus("Error de conexión") }
  finally { stopForeground(STOP_FOREGROUND_DETACH); stopSelf() }
 }

 private fun command(raw:String){
  when(raw.substringBefore(" ").substringBefore("@").lowercase()){
   "/start","/iniciar" -> sendMessage(admin.toString(),"🤖 PDF Bot Miniaturas está listo.\n/procesar - Publicar PDF\n/estado - Consultar estado\n/detener - Detener")
   "/procesar" -> { if(worker?.isAlive==true) sendMessage(admin.toString(),"Ya hay un procesamiento en marcha.") else { startProcessingWorker(); sendMessage(admin.toString(),"▶️ Procesamiento solicitado.") } }
   "/detener" -> { worker?.interrupt(); sendMessage(admin.toString(),"⏸ Solicitud de detención recibida.") }
   "/estado" -> sendMessage(admin.toString(),"Estado: ${if(worker?.isAlive==true) "Procesando" else "En espera"}")
  }
 }

 private fun startProcessingWorker(){if(worker?.isAlive==true)return;worker=Thread{processPdfs()}.apply{name="PdfPublisher";start()}}

 private fun processPdfs(){
  val uri=getSharedPreferences(PREFS,MODE_PRIVATE).getString("folder_uri",null)?.let(Uri::parse)?:return
  val root=DocumentFile.fromTreeUri(this,uri)?:return
  val docs=mutableListOf<DocumentFile>(); val stack=ArrayDeque<DocumentFile>(); stack.add(root)
  var runStarted=System.currentTimeMillis()
  val logFile=File(filesDir,"pdfbot_latest.log")
  var sent=0;var big=0;var errors=0;var hitomiMatches=0;var hitomiMisses=0;var skippedSafety=0
  var tagged=0;var noTags=0;var skippedNoTags=0;var skippedAlreadySent=0;var testedOnly=0;var completed=0
  try {
   while(stack.isNotEmpty()){
    checkStop(); val d=stack.removeLast()
    for(c in d.listFiles()){ if(c.isDirectory) stack.add(c) else if(c.isFile&&c.name?.endsWith(".pdf",true)==true) docs.add(c) }
   }
   docs.sortBy{it.name?.lowercase()?:""}
   runStarted=System.currentTimeMillis()
   logFile.writeText("PDF BOT - INFORME DE PROCESAMIENTO\nInicio: $runStarted\nPDF encontrados: ${docs.size}\n\n")
   getSharedPreferences(PREFS,MODE_PRIVATE).edit().putInt("run_skipped_no_tags",0).putInt("run_skipped_already_sent",0).apply()
   saveRunState("",0,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
   adminMessage("🚀 Procesamiento iniciado. Encontrados: ${docs.size} PDF.\n🔎 Búsqueda cruzada: Hitomi, nHentai, E-Hentai, MangaDex y HentaiEra.")
   for((idx,doc) in docs.withIndex()){
    val name=doc.name?:"documento.pdf"
    try{
     checkStop()
     val size=doc.length()
     val runPrefs=getSharedPreferences(PREFS,MODE_PRIVATE)
     val tagTestMode=runPrefs.getBoolean("tag_test_mode",false)
     saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,if(tagTestMode)"Prueba de etiquetas" else "Procesando",true)
     val fileKey=doc.uri.toString()
     val previouslySent=runPrefs.getStringSet("sent_pdf_uris",emptySet())?.contains(fileKey)==true
     val resendPreviouslySent=runPrefs.getBoolean("resend_previously_sent",true)
     if(previouslySent && !resendPreviouslySent && !tagTestMode){
      skippedAlreadySent++;completed++
      runPrefs.edit().putInt("run_skipped_already_sent",skippedAlreadySent).apply()
      recordRecentResult(name,"⏭ YA PUBLICADO · OMITIDO")
      appendRunLog(logFile,"OMITIDO YA PUBLICADO | Archivo: $name | Este documento ya se envió correctamente en una ejecución anterior y la opción de reenvío está desactivada.")
      saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
      notifyProgress("Ya publicado, omitido: $name",completed,docs.size)
      continue
     }
     if(size>50L*1024*1024 && !tagTestMode){
      big++;completed++
      appendRunLog(logFile,"OMITIDO | $name | supera el límite actual de 50 MB")
      recordRecentResult(name,"— OMITIDO (>50 MB)")
      saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
      notifyProgress("Omitido por tamaño: $name",completed,docs.size)
      continue
     }
     // Cada activación vuelve a publicar todos los PDF; no se consulta registro anti-duplicados.
     var lookupError: String? = null
     val lookupStarted=System.currentTimeMillis()
     val match=try{MultiSourceTagClient.findByPdfName(name)}catch(e:Exception){lookupError=e.message?: "error";adminMessage("⚠️ Búsqueda de etiquetas falló con $name: $lookupError");null}
     if(MultiSourceTagClient.lastDiagnostic.startsWith("Búsqueda bloqueada:")) {
      skippedSafety++;completed++
      appendRunLog(logFile,"EXCLUIDO POR FILTRO DE SEGURIDAD | Archivo: $name | ${MultiSourceTagClient.lastDiagnostic} | No se consultaron fuentes y no se publicó portada ni PDF.")
      recordRecentResult(name,"⛔ EXCLUIDO POR SEGURIDAD")
      saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
      notifyProgress("Excluido por filtro de seguridad: $name",completed,docs.size)
      continue
     }
     val isDiagnosticTarget = name.contains("Anata Shika Mienai",true)||name.contains("Chichi no Aijin 10sai",true)
     if(match==null) hitomiMisses++ else hitomiMatches++
     if(isDiagnosticTarget) adminMessage("🧪 DIAGNÓSTICO BÚSQUEDA MULTIFUENTE\nArchivo: $name\nResultado: ${if(match==null) "SIN COINCIDENCIA" else "COINCIDENCIA: ${match.title}"}\nExcepción: ${lookupError ?: "ninguna"}\nDetalle: ${MultiSourceTagClient.lastDiagnostic}")
     val lookupElapsed=System.currentTimeMillis()-lookupStarted
     val tags=match?.let{HitomiClient.hashtags(it.tags)}.orEmpty()
     if(tags.isNotBlank())tagged++ else noTags++
     val sendWithoutTags=getSharedPreferences(PREFS,MODE_PRIVATE).getBoolean("send_without_tags",true)
     recordRecentResult(name,if(tags.isNotBlank())"✓ CON ETIQUETAS" else if(sendWithoutTags)"✕ SIN ETIQUETAS · SE ENVIARÁ" else "⏭ SIN ETIQUETAS · OMITIDO")
     appendRunLog(logFile,buildString{
      append(if(tags.isNotBlank())"CON ETIQUETAS" else "SIN ETIQUETAS")
      append(" | Archivo: $name\n")
      append("Título: ${match?.title ?: "Sin coincidencia"}\n")
      append("Fuentes: ${match?.sources?.joinToString().orEmpty()}\n")
      append("Tiempo total de búsqueda: ${lookupElapsed} ms\n")
      append("Etiquetas: ${tags.ifBlank { "#sin_etiquetas" }}\n")
      append("Diagnóstico: ${MultiSourceTagClient.lastDiagnostic}\n")
      append("--------------------------------------------------")
     })
     saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
     if(tags.isBlank() && !sendWithoutTags && !tagTestMode){
      skippedNoTags++;completed++
      getSharedPreferences(PREFS,MODE_PRIVATE).edit().putInt("run_skipped_no_tags",skippedNoTags).apply()
      appendRunLog(logFile,"OMITIDO SIN ETIQUETAS | Archivo: $name | Preferencia desactivada; no se envió portada ni PDF.")
      saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
      notifyProgress("Omitido sin etiquetas: $name",completed,docs.size)
      continue
     }
     if(tagTestMode){
      testedOnly++;completed++
      appendRunLog(logFile,"MODO PRUEBA | Archivo: $name | ${if(tags.isNotBlank())"ETIQUETAS ENCONTRADAS: $tags" else "SIN ETIQUETAS"} | No se generó portada ni se envió ningún archivo a Telegram.")
      recordRecentResult(name,if(tags.isNotBlank())"🧪 PRUEBA · CON ETIQUETAS" else "🧪 PRUEBA · SIN ETIQUETAS")
      saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando prueba",true)
      notifyProgress("Revisión de etiquetas: $name",completed,docs.size)
      continue
     }
     // Los hashtags y metadatos se publican únicamente en la imagen de portada.
     // El documento PDF se envía sin caption: Telegram ya muestra su nombre de archivo.
     val caption=buildString {
      append("📖 ");append(name.take(350))
      append("\n")
      append(if (tags.isNotBlank()) tags else "#sin_etiquetas")
     }.take(1000)
     val cover=makeCover(doc)
     try{cover.inputStream().use{upload("sendPhoto","photo",it,cover.name,"image/jpeg",caption)}}finally{cover.delete()}
     checkStop()
     val input=contentResolver.openInputStream(doc.uri)?:error("No se pudo abrir el PDF")
     input.use{upload("sendDocument","document",it,name,"application/pdf")}
     synchronized(this){
      val sentUris=getSharedPreferences(PREFS,MODE_PRIVATE).getStringSet("sent_pdf_uris",emptySet())?.toMutableSet()?:mutableSetOf()
      sentUris.add(fileKey)
      getSharedPreferences(PREFS,MODE_PRIVATE).edit().putStringSet("sent_pdf_uris",sentUris).apply()
     }
     sent++;completed++
     saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
     notifyProgress("Publicando $name",completed,docs.size)
    }catch(e:InterruptedException){throw e}catch(e:Exception){
     errors++;completed++
     recordRecentResult(name,"⚠ ERROR")
     appendRunLog(logFile,"ERROR | $name | ${e.javaClass.simpleName}: ${e.message ?: "fallo sin detalle"}")
     saveRunState(name,completed,docs.size,tagged,noTags,errors,runStarted,"Procesando",true)
     notifyProgress("Error con $name",completed,docs.size)
     adminMessage("⚠️ Error con ${doc.name}: ${e.message?:"fallo"}")
    }
   }
   appendRunLog(logFile,"\nRESUMEN | Modo: ${if(getSharedPreferences(PREFS,MODE_PRIVATE).getBoolean("tag_test_mode",false))"SOLO ETIQUETAS" else "PUBLICACIÓN"} | Revisados solo para etiquetas: $testedOnly | Publicados: $sent | Con etiquetas: $tagged | Sin etiquetas: $noTags | Omitidos sin etiquetas: $skippedNoTags | Omitidos ya publicados: $skippedAlreadySent | Omitidos >50 MB: $big | Excluidos por seguridad: $skippedSafety | Errores: $errors")
   saveRunState("",completed,docs.size,tagged,noTags,errors,runStarted,"Proceso terminado",false)
   adminMessage("✅ Procesamiento finalizado.\nModo: ${if(getSharedPreferences(PREFS,MODE_PRIVATE).getBoolean("tag_test_mode",false))"SOLO ETIQUETAS (sin envíos)" else "PUBLICACIÓN"}\nRevisados solo para etiquetas: $testedOnly\nPublicados: $sent\nCon etiquetas: $tagged\nSin etiquetas: $noTags\nOmitidos por no tener etiquetas: $skippedNoTags\nOmitidos porque ya estaban publicados: $skippedAlreadySent\nExcluidos por filtro de seguridad: $skippedSafety\nCoincidencias multifuente: $hitomiMatches\nSin coincidencia: $hitomiMisses\nSuperiores a 50 MB: $big\nErrores: $errors")
   notifyProgress("Proceso terminado: $sent publicados",completed,docs.size)
  }catch(e:InterruptedException){
   saveRunState("",completed,docs.size,tagged,noTags,errors,runStarted,"Detenido por el usuario",false)
   appendRunLog(logFile,"\nPROCESAMIENTO DETENIDO POR EL USUARIO")
   adminMessage("⏸ Procesamiento detenido. Puedes reanudar con /procesar.");notifyStatus("Procesamiento detenido")
  }
 }

 private fun makeCover(doc:DocumentFile):File{
  val fd=contentResolver.openFileDescriptor(doc.uri,"r")?:error("No se pudo abrir el PDF")
  val out=File(cacheDir,"cover_${System.nanoTime()}.jpg")
  fd.use{pfd->PdfRenderer(pfd).use{renderer->
   if(renderer.pageCount<1)error("PDF sin páginas")
   renderer.openPage(0).use{page->
    val scale=minOf(1600f/page.width,1600f/page.height,1.5f)
    val bmp=Bitmap.createBitmap((page.width*scale).toInt().coerceAtLeast(1),(page.height*scale).toInt().coerceAtLeast(1),Bitmap.Config.ARGB_8888)
    try{bmp.eraseColor(android.graphics.Color.WHITE);page.render(bmp,null,null,PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);FileOutputStream(out).use{bmp.compress(Bitmap.CompressFormat.JPEG,88,it)}}finally{bmp.recycle()}
   }
  }}
  return out
 }

 private fun upload(method:String,field:String,input:InputStream,filename:String,mime:String,caption:String?=null){
  val boundary="----PdfBot${System.nanoTime()}"
  val conn=(URL(api+method).openConnection() as HttpURLConnection).apply{requestMethod="POST";doOutput=true;connectTimeout=30000;readTimeout=300000;setRequestProperty("Content-Type","multipart/form-data; boundary=$boundary")}
  conn.outputStream.use{out->
   part(out,boundary,"chat_id",channel);if(caption!=null)part(out,boundary,"caption",caption)
   out.write("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"${filename.replace("\"","_")}\"\r\nContent-Type: $mime\r\n\r\n".toByteArray())
   input.copyTo(out);out.write("\r\n--$boundary--\r\n".toByteArray())
  }
  val code=conn.responseCode;val body=(if(code in 200..299)conn.inputStream else conn.errorStream).bufferedReader().use{it.readText()};conn.disconnect()
  val json=JSONObject(body);if(!json.optBoolean("ok"))error(json.optString("description","Telegram HTTP $code"))
 }
 private fun part(out:OutputStream,b:String,n:String,v:String){out.write("--$b\r\nContent-Disposition: form-data; name=\"$n\"\r\n\r\n$v\r\n".toByteArray())}
 private fun sendMessage(chat:String,text:String){call("sendMessage",JSONObject().put("chat_id",chat).put("text",text))}
 private fun adminMessage(text:String){try{sendMessage(admin.toString(),text)}catch(_:Exception){}}
 private fun callObject(method:String,data:JSONObject,timeout:Int=30000):JSONObject{
  val c=(URL(api+method).openConnection() as HttpURLConnection).apply{requestMethod="POST";doOutput=true;connectTimeout=20000;readTimeout=timeout;setRequestProperty("Content-Type","application/json; charset=utf-8")}
  c.outputStream.use{it.write(data.toString().toByteArray())}
  val code=c.responseCode;val body=(if(code in 200..299)c.inputStream else c.errorStream).bufferedReader().use{it.readText()};c.disconnect()
  val j=JSONObject(body);if(!j.optBoolean("ok"))error(j.optString("description","Telegram HTTP $code"))
  return j
 }
 private fun call(method:String,data:JSONObject,timeout:Int=30000):JSONArray{
  val c=(URL(api+method).openConnection() as HttpURLConnection).apply{requestMethod="POST";doOutput=true;connectTimeout=20000;readTimeout=timeout;setRequestProperty("Content-Type","application/json; charset=utf-8")}
  c.outputStream.use{it.write(data.toString().toByteArray())}
  val code=c.responseCode;val body=(if(code in 200..299)c.inputStream else c.errorStream).bufferedReader().use{it.readText()};c.disconnect()
  val j=JSONObject(body);if(!j.optBoolean("ok"))error(j.optString("description","Telegram HTTP $code"))
  return j.opt("result") as? JSONArray ?: JSONArray()
 }
 private fun checkStop(){if(stopped.get()||Thread.currentThread().isInterrupted)throw InterruptedException()}
 private fun createChannel(){if(Build.VERSION.SDK_INT>=26)getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CH,"PDF Bot",NotificationManager.IMPORTANCE_LOW))}
 private fun makeNotification(text:String,ongoing:Boolean,done:Int=0,total:Int=0):Notification{
  val stop=PendingIntent.getService(this,1,Intent(this,BotService::class.java).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val open=PendingIntent.getActivity(this,2,Intent(this,MainActivity::class.java),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  val b=if(Build.VERSION.SDK_INT>=26)Notification.Builder(this,CH)else Notification.Builder(this)
  b.setSmallIcon(android.R.drawable.stat_sys_upload).setContentTitle("PDF Bot Telegram").setContentText(text).setContentIntent(open).setOngoing(ongoing).setOnlyAlertOnce(true)
  if(total>0)b.setProgress(total,done.coerceAtMost(total),false)
  if(ongoing)b.addAction(android.R.drawable.ic_media_pause,"Detener",stop)
  return b.build()
 }
 private fun foreground(text:String){val n=makeNotification(text,true);if(Build.VERSION.SDK_INT>=29)startForeground(ID,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)else startForeground(ID,n)}
 private fun notifyStatus(text:String){getSystemService(NotificationManager::class.java).notify(ID,makeNotification(text,true))}
 private fun notifyProgress(text:String,done:Int,total:Int){getSystemService(NotificationManager::class.java).notify(ID,makeNotification(text,true,done,total))}
 private fun recordRecentResult(name:String,result:String){
  val p=getSharedPreferences(PREFS,MODE_PRIVATE)
  val previous=p.getString("run_recent_results","").orEmpty().lineSequence().filter{it.isNotBlank()}.toList()
  val next=(listOf("$result | $name")+previous).take(12).joinToString("\n")
  p.edit().putString("run_recent_results",next).apply()
 }
 private fun saveRunState(current:String,done:Int,total:Int,tagged:Int,noTags:Int,errors:Int,started:Long,status:String,active:Boolean){
  getSharedPreferences(PREFS,MODE_PRIVATE).edit()
   .putString("run_current",current).putInt("run_done",done).putInt("run_total",total)
   .putInt("run_tagged",tagged).putInt("run_no_tags",noTags).putInt("run_errors",errors)
   .putLong("run_started",started).putString("run_status",status).putBoolean("run_active",active).apply()
 }
 private fun appendRunLog(file:File,line:String){synchronized(file){file.appendText(line+"\n",Charsets.UTF_8)}}
 override fun onDestroy(){stopped.set(true);worker?.interrupt();poller?.interrupt();super.onDestroy()}
 override fun onBind(intent:Intent?):IBinder?=null
}
