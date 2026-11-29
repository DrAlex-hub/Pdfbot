package com.example.pdfmanager
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.documentfile.provider.DocumentFile
import java.io.File

class MainActivity : Activity() {
 private val prefs by lazy { getSharedPreferences(BotService.PREFS, MODE_PRIVATE) }
 private lateinit var page:LinearLayout
 private lateinit var status:TextView
 private lateinit var folder:TextView
 private lateinit var progressText:TextView
 private lateinit var currentFile:TextView
 private lateinit var etaText:TextView
 private lateinit var countsText:TextView
 private lateinit var recentText:TextView
 private lateinit var progressBar:ProgressBar
 private lateinit var token:EditText
 private lateinit var channel:EditText
 private lateinit var admin:EditText
 private val handler=Handler(Looper.getMainLooper())
 private val refresh=object:Runnable{override fun run(){refreshProgress();handler.postDelayed(this,1000)}}
 private val bg=Color.rgb(10,10,12);private val panel=Color.rgb(25,25,29);private val red=Color.rgb(220,28,48);private val white=Color.rgb(245,245,247);private val muted=Color.rgb(165,165,173)
 override fun onCreate(savedInstanceState:Bundle?){super.onCreate(savedInstanceState);showHome()}
 override fun onResume(){super.onResume();handler.removeCallbacks(refresh);handler.post(refresh)}
 override fun onPause(){handler.removeCallbacks(refresh);super.onPause()}
 private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
 private fun card()=LinearLayout(this).apply{orientation=1;setPadding(dp(18),dp(16),dp(18),dp(16));background=GradientDrawable().apply{setColor(panel);cornerRadius=dp(18).toFloat();setStroke(dp(1),Color.rgb(48,48,54))}}
 private fun text(v:String,s:Float,c:Int=white,b:Boolean=false)=TextView(this).apply{text=v;textSize=s;setTextColor(c);if(b)typeface=Typeface.create("sans-serif",Typeface.BOLD)}
 private fun action(v:String,p:Boolean=true,click:()->Unit)=Button(this).apply{text=v;isAllCaps=false;textSize=15f;setTextColor(white);backgroundTintList=android.content.res.ColorStateList.valueOf(if(p)red else Color.rgb(55,55,62));setOnClickListener{click()}}
 private fun base(){page=LinearLayout(this).apply{orientation=1;setPadding(dp(20),dp(20),dp(20),dp(24));setBackgroundColor(bg)};setContentView(ScrollView(this).apply{setBackgroundColor(bg);isFillViewport=true;addView(page)})}
 private fun add(v:View,top:Int=0){page.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(top)})}
 private fun showHome(){
  base();val h=LinearLayout(this).apply{orientation=0;gravity=Gravity.CENTER_VERTICAL};val title=LinearLayout(this).apply{orientation=1;layoutParams=LinearLayout.LayoutParams(0,-2,1f)}
  title.addView(text("PDF BOT",27f,white,true));title.addView(text("TELEGRAM  ·  MULTI-SOURCE",11f,red,true));h.addView(title);h.addView(action("⚙ Ajustes",false){showSettings()});add(h)
  add(text("Publica tus PDF con portada y etiquetas.",14f,muted),8)
  val state=card();state.addView(text("ESTADO DEL BOT",11f,red,true));status=text("En espera",20f,white,true);state.addView(status);state.addView(text("Procesamiento en segundo plano.",12f,muted));add(state,18)
  val monitor=card();monitor.addView(text("PROGRESO EN TIEMPO REAL",11f,red,true));progressText=text("Sin procesamiento activo",22f,white,true);monitor.addView(progressText)
  progressBar=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100;progressTintList=android.content.res.ColorStateList.valueOf(red)};monitor.addView(progressBar,LinearLayout.LayoutParams(-1,dp(8)).apply{topMargin=dp(9)})
  currentFile=text("Archivo actual: —",13f,white);monitor.addView(currentFile);etaText=text("Tiempo estimado: —",12f,muted);monitor.addView(etaText)
  countsText=text("Con etiquetas: 0 · Sin etiquetas: 0 · Errores: 0",12f,muted);monitor.addView(countsText)
  recentText=text("Últimos resultados: todavía no hay archivos procesados.",12f,white);monitor.addView(recentText,LinearLayout.LayoutParams(-1,-2).apply{topMargin=dp(10)});add(monitor,14)
  val noTagCard=card();noTagCard.addView(text("ARCHIVOS SIN ETIQUETAS",11f,red,true))
  noTagCard.addView(text("Decide si se publican con #sin_etiquetas o si se omiten.",12f,muted))
  val noTagSwitch=Switch(this).apply {
   text="Enviar PDF sin etiquetas";textSize=15f;setTextColor(white)
   isChecked=prefs.getBoolean("send_without_tags",true)
   thumbTintList=android.content.res.ColorStateList.valueOf(red)
   trackTintList=android.content.res.ColorStateList.valueOf(Color.rgb(110,45,52))
   setOnCheckedChangeListener { _, enabled ->
    prefs.edit().putBoolean("send_without_tags",enabled).apply()
    Toast.makeText(this@MainActivity,if(enabled)"Se enviarán también los PDF sin etiquetas." else "Los PDF sin etiquetas se omitirán.",Toast.LENGTH_SHORT).show()
   }
  }
  noTagCard.addView(noTagSwitch);add(noTagCard,14)
  val testCard=card();testCard.addView(text("MODO DE PRUEBA",11f,red,true))
  testCard.addView(text("Busca y evalúa etiquetas, genera el informe y actualiza el progreso, pero no crea portadas ni envía fotos o PDF al canal. También revisa archivos grandes y archivos ya publicados.",12f,muted))
  val testSwitch=Switch(this).apply {
   text="Solo revisar etiquetas (no enviar al canal)";textSize=15f;setTextColor(white)
   isChecked=prefs.getBoolean("tag_test_mode",false)
   thumbTintList=android.content.res.ColorStateList.valueOf(red)
   trackTintList=android.content.res.ColorStateList.valueOf(Color.rgb(110,45,52))
   setOnCheckedChangeListener { _, enabled ->
    prefs.edit().putBoolean("tag_test_mode",enabled).apply()
    Toast.makeText(this@MainActivity,if(enabled)"Modo prueba activado: no se enviarán archivos a Telegram." else "Modo publicación activado.",Toast.LENGTH_SHORT).show()
   }
  }
  testCard.addView(testSwitch);add(testCard,14)
  val resendCard=card();resendCard.addView(text("PDF YA PUBLICADOS",11f,red,true))
  resendCard.addView(text("Activa esta opción para volver a enviar los archivos que la aplicación ya publicó anteriormente. Si la desactivas, los reconocerá y los omitirá automáticamente.",12f,muted))
  val resendSwitch=Switch(this).apply {
   text="Reenviar PDF ya enviados";textSize=15f;setTextColor(white)
   isChecked=prefs.getBoolean("resend_previously_sent",true)
   thumbTintList=android.content.res.ColorStateList.valueOf(red)
   trackTintList=android.content.res.ColorStateList.valueOf(Color.rgb(110,45,52))
   setOnCheckedChangeListener { _, enabled ->
    prefs.edit().putBoolean("resend_previously_sent",enabled).apply()
    Toast.makeText(this@MainActivity,if(enabled)"Se volverán a enviar los PDF ya publicados." else "Los PDF ya publicados se omitirán.",Toast.LENGTH_SHORT).show()
   }
  }
  resendCard.addView(resendSwitch);add(resendCard,14)
  val fc=card();fc.addView(text("CARPETA DE DOCUMENTOS",11f,red,true));folder=text("Carpeta: "+folderName(),14f,white);fc.addView(folder)
  fc.addView(action("Seleccionar carpeta PDF",false){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE),4102)});add(fc,14)
  add(action("▶ INICIAR BOT / TELEGRAM",true){if(configurationReady()){val i=Intent(this,BotService::class.java).setAction(BotService.START);if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(i)else startService(i);status.text="Conectando con Telegram…"}else{showSettings()}},18)
  add(action("▶ PROCESAR CARPETA AHORA",true){if(configurationReady()){val i=Intent(this,BotService::class.java).setAction(BotService.PROCESS);if(android.os.Build.VERSION.SDK_INT>=26)startForegroundService(i)else startService(i);status.text="Iniciando procesamiento…"}else{showSettings()}},7)
  add(action("■ DETENER BOT",false){startService(Intent(this,BotService::class.java).setAction(BotService.STOP));status.text="Detención solicitada."},7)
  add(action("📄 EXPORTAR INFORME DE BÚSQUEDA",false){val i=Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/plain").putExtra(Intent.EXTRA_TITLE,"PDFBot_informe_${System.currentTimeMillis()}.txt");startActivityForResult(i,4103)},7)
  val info=card();info.addView(text("INFORME DETALLADO",11f,red,true));info.addView(text("Incluye el resultado de cada PDF, fuentes consultadas, tiempos, etiquetas y motivos de fallo o ausencia de coincidencia.",12f,muted));info.addView(text("/procesar · /estado · /detener",13f,white));add(info,16)
  add(text("PDF BOT  •  Versión 1.5.2",11f,muted).apply{gravity=Gravity.CENTER},20);refreshProgress()
 }
 private fun refreshProgress(){
  if(!::progressText.isInitialized)return
  val running=prefs.getBoolean("run_active",false);val done=prefs.getInt("run_done",0);val total=prefs.getInt("run_total",0)
  val tagged=prefs.getInt("run_tagged",0);val none=prefs.getInt("run_no_tags",0);val skipped=prefs.getInt("run_skipped_no_tags",0);val errors=prefs.getInt("run_errors",0)
  val current=prefs.getString("run_current","").orEmpty();val start=prefs.getLong("run_started",0L);val elapsed=if(start>0)System.currentTimeMillis()-start else 0L
  val remain=if(done>0&&total>done)(elapsed.toDouble()/done*(total-done)).toLong()else 0L
  progressText.text=if(total>0)"$done / $total PDF" else "Sin procesamiento activo";progressBar.progress=if(total>0)(done*100/total).coerceIn(0,100)else 0
  currentFile.text=if(current.isBlank())"Archivo actual: —" else "Archivo actual: $current"
  etaText.text=if(running&&done>0&&total>done)"Tiempo estimado restante: ${duration(remain)}" else if(running)"Calculando tiempo restante…" else "Estado: "+(prefs.getString("run_status","En espera")?:"En espera")
  countsText.text="Con etiquetas: $tagged · Sin etiquetas: $none · Omitidos: $skipped · Errores: $errors"
  recentText.text="RESULTADOS RECIENTES\\n"+(prefs.getString("run_recent_results","").orEmpty().ifBlank{"Todavía no hay archivos procesados."});status.text=if(running)"Procesando archivos…" else (prefs.getString("run_status","En espera")?:"En espera")
 }
 private fun duration(ms:Long):String{val s=(ms/1000).coerceAtLeast(0);return if(s<60)"${s}s"else if(s<3600)"${s/60}m ${s%60}s"else "${s/3600}h ${(s%3600)/60}m"}
 private fun exportTo(uri:Uri){val f=File(filesDir,"pdfbot_latest.log");try{contentResolver.openOutputStream(uri)?.use{o->if(f.exists())f.inputStream().use{it.copyTo(o)}else o.write("Todavía no hay informe.\n".toByteArray())};Toast.makeText(this,"Informe exportado.",Toast.LENGTH_SHORT).show()}catch(e:Exception){Toast.makeText(this,"Error al exportar: ${e.message}",Toast.LENGTH_LONG).show()}}
 private fun showSettings(){
  base();val h=LinearLayout(this).apply{orientation=0;gravity=Gravity.CENTER_VERTICAL};h.addView(action("‹ Volver",false){showHome()});h.addView(text(" CONFIGURACIÓN",19f,white,true));add(h)
  val c=card();c.addView(text("TOKEN DE TELEGRAM",11f,red,true));token=field("Token del bot",prefs.getString("token","")?:"",true);c.addView(token,fieldParams())
  c.addView(text("ID DEL CANAL DESTINO",11f,red,true));channel=field("@canal o ID -100…",prefs.getString("channel","")?:"");c.addView(channel,fieldParams())
  c.addView(text("TU ID DE TELEGRAM (ADMINISTRADOR)",11f,red,true));admin=field("ID numérico",prefs.getString("admin","")?:"");admin.inputType=InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED;c.addView(admin,fieldParams());add(c,18)
  add(action("GUARDAR CONFIGURACIÓN",true){if(save()){Toast.makeText(this,"Configuración guardada.",Toast.LENGTH_SHORT).show();showHome()}},16)
 }
 private fun field(h:String,v:String,secret:Boolean=false)=EditText(this).apply{hint=h;setText(v);textSize=15f;setTextColor(white);setHintTextColor(muted);setSingleLine(true);inputType=if(secret)InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT;background=GradientDrawable().apply{setColor(Color.rgb(15,15,18));cornerRadius=dp(11).toFloat();setStroke(dp(1),Color.rgb(70,45,50))};setPadding(dp(13),dp(11),dp((13)),dp(11))}
 private fun fieldParams()=LinearLayout.LayoutParams(-1,dp(52)).apply{topMargin=dp(8)}
 private fun folderName():String{val u=prefs.getString("folder_uri",null)?.let(Uri::parse)?:return "No seleccionada";return DocumentFile.fromTreeUri(this,u)?.name?:"Seleccionada"}
 private fun configurationReady()=!prefs.getString("token","").isNullOrBlank()&&!prefs.getString("channel","").isNullOrBlank()&&(prefs.getString("admin","0")?.toLongOrNull()?:0L)!=0L&&!prefs.getString("folder_uri",null).isNullOrBlank()
 private fun save():Boolean{val t=token.text.toString().trim();val c=channel.text.toString().trim();val a=admin.text.toString().trim();if(t.isEmpty()||c.isEmpty()||a.toLongOrNull()==null||a=="0"){Toast.makeText(this,"Revisa token, canal e ID.",Toast.LENGTH_LONG).show();return false};prefs.edit().putString("token",t).putString("channel",c).putString("admin",a).apply();return true}
 @Deprecated("SAF")
 override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){super.onActivityResult(requestCode,resultCode,data);if(resultCode!=RESULT_OK)return
  if(requestCode==4102){val u=data?.data?:return;val flags=data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION);contentResolver.takePersistableUriPermission(u,flags);prefs.edit().putString("folder_uri",u.toString()).apply();if(::folder.isInitialized)folder.text="Carpeta: "+folderName()}
  if(requestCode==4103){val u=data?.data?:return;exportTo(u)}
 }
}
